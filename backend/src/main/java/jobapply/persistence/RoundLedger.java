package jobapply.persistence;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import jobapply.domain.Actor;
import jobapply.domain.ApplicationStateMachine;
import jobapply.domain.HiringRound;
import jobapply.domain.Job;
import jobapply.domain.JobEvent;
import jobapply.domain.JobStatus;
import jobapply.domain.Outcome;
import jobapply.domain.Phase;
import jobapply.domain.Rounds;
import jobapply.domain.Transition;

/** 轮次与复盘（C014-A，{@link JobLedger} 的方法簇）：记下或更新一轮、阶段跟着轮次走、写一轮的复盘。 */
final class RoundLedger {

    private final LedgerCore core;
    private final CheckCycles cycles;

    RoundLedger(LedgerCore core, CheckCycles cycles) {
        this.core = core;
        this.cycles = cycles;
    }

    /** 见 {@link JobLedger#recordRound}；调用方已经在写锁里。 */
    Job recordRoundLocked(String projectId, String jobId, String sessionId, Integer seq, Map<String, String> fields,
                          String note) {
        core.requireProjectAndSession(projectId, sessionId);
        Job current = core.jobs.load(projectId, jobId);
        JobStatus status = current.status();
        if (status.phase() == null || status.phase() == Phase.PREP) {
            throw new IllegalArgumentException(jobId + " 还没记为已投递（现在是 " + status.label() + "）。用户说已经投了、"
                    + "有了笔试或面试时，先 mark_submitted，再记轮次");
        }
        Rounds currentRounds = current.rounds();
        List<HiringRound> rounds = new ArrayList<>(currentRounds.list());
        // 没给 seq 时，名称一样的那一轮就是同一轮（重复调用不多加一轮），没有才加在最后
        String name = fields.get("name") == null ? null : fields.get("name").strip();
        int target = seq != null ? seq : rounds.stream().filter(r -> r.name().equalsIgnoreCase(name))
                .mapToInt(HiringRound::seq).findFirst()
                .orElse(rounds.stream().mapToInt(HiringRound::seq).max().orElse(0) + 1);
        HiringRound old = rounds.stream().filter(r -> r.seq() == target).findFirst().orElse(null);
        Map<String, Object> merged = old == null ? new LinkedHashMap<>() : new LinkedHashMap<>(old.toMap());
        merged.put("seq", target);
        fields.forEach((key, value) -> {
            if (value != null && !value.isBlank()) {
                merged.put(key, value.strip());
            }
        });
        merged.putIfAbsent("result", "pending");
        merged.putIfAbsent("result_source", "user");
        String before = old == null ? null : old.result();
        if (!Objects.equals(before, merged.get("result")) && !"pending".equals(merged.get("result"))) {
            merged.put("result_at", core.now());
        }
        HiringRound round = HiringRound.fromMap(merged);
        if (round.equals(old)) {
            return current;
        }
        rounds.removeIf(r -> r.seq() == target);
        rounds.add(round);
        rounds.sort(Comparator.comparingInt(HiringRound::seq));

        LocalDate today = LocalDate.now(core.clock);
        StringBuilder said = new StringBuilder(round.name()).append("（").append(round.type()).append("）")
                .append(round.result());
        if (old != null && HiringRound.UNKNOWN.equals(old.effectiveResult(today)) && !"pending".equals(round.result())) {
            said.append("，之前算作 unknown（用户未同步）");
        }
        if (note != null && !note.isBlank()) {
            said.append("：").append(note.strip());
        }
        Phase derived = HiringRound.phaseOf(rounds);
        JobStatus nextStatus = status;
        JobEvent phaseEvent = null;
        if (status.phase() != Phase.CLOSED) {
            if (derived == Phase.CLOSED) {
                nextStatus = ApplicationStateMachine.next(status,
                        new Transition.Close(Outcome.REJECTED, "挂在第 " + round.seq() + " 轮 " + round.name()), Actor.USER);
                phaseEvent = core.event(sessionId, Actor.USER, JobEvent.Type.CLOSED, status, nextStatus,
                        "挂在第 " + round.seq() + " 轮 " + round.name(), null);
            } else if (derived != status.phase() && status.phase() != Phase.OFFER) {
                nextStatus = ApplicationStateMachine.next(status, new Transition.ChangePhase(derived), Actor.USER);
                phaseEvent = core.event(sessionId, Actor.USER, JobEvent.Type.PHASE_CHANGED, status, nextStatus,
                        said.toString(), null);
            }
        }
        Job next = current.withStatus(nextStatus);
        if (phaseEvent != null && nextStatus.phase() == Phase.CLOSED) {
            next = next.with(next.closure().closed(phaseEvent.reason(), core.now()));
        }
        HiringRound upcoming = rounds.stream()
                .filter(r -> "pending".equals(r.result()) && HiringRound.day(r.scheduledAt()) != null
                        && !HiringRound.day(r.scheduledAt()).isBefore(today))
                .min(Comparator.comparing(r -> HiringRound.day(r.scheduledAt()))).orElse(null);
        next = next.with(new Rounds(rounds,
                upcoming == null ? null : new Rounds.NextEvent(upcoming.name(), upcoming.scheduledAt())));
        // 下次提醒去看：这一轮还没到就从那天算，否则从今天算；从还没到的那一轮算的，改间隔时不重排（C026）
        LocalDate roundDay = HiringRound.day(round.date());
        LocalDate base = roundDay != null && roundDay.isAfter(today) ? roundDay : today;
        boolean closed = nextStatus.phase() == Phase.CLOSED;
        next = next.with(next.schedule().withNext(closed ? null
                : base.plusDays(cycles.checkEveryDays(projectId)).toString(), base.isAfter(today)));
        JobEvent roundEvent = core.event(sessionId, Actor.USER, JobEvent.Type.ROUND_RECORDED, status, status,
                said.toString(), null);

        core.jobs.update(next);
        core.appendEvent(next, roundEvent);
        if (phaseEvent != null) {
            core.appendEvent(next, phaseEvent);
        }
        core.afterChange(projectId, sessionId, jobId);
        return next;
    }

    /** 见 {@link JobLedger#saveReview}。 */
    Path saveReview(String projectId, String jobId, String sessionId, int seq, RoundReviews.Review review) {
        return core.write(() -> {
            LedgerCore.require(review, "review");
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            Rounds currentRounds = current.rounds();
            List<HiringRound> rounds = new ArrayList<>(currentRounds.list());
            HiringRound round = rounds.stream().filter(r -> r.seq() == seq).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(jobId + " 还没有第 " + seq
                            + " 轮，先用 record_round 记下这一轮"));
            for (RoundReviews.Question q : review.questions()) {
                if (q.title() == null || q.title().isBlank()) {
                    throw new IllegalArgumentException("每道题都要有 title");
                }
                if (q.status() != null && !RoundReviews.REVIEW_STATES.contains(q.status())) {
                    throw new IllegalArgumentException("复习状态只能是 todo / reviewed / mastered");
                }
            }
            Path file = core.layout.roundReview(projectId, jobId, seq, round.type());
            String relative = "rounds/" + file.getFileName();
            HiringRound reviewed = round.withReview(relative, review.questions().size(), review.topics());
            rounds.replaceAll(r -> r.seq() == seq ? reviewed : r);

            if (round.review() != null && !round.review().equals(relative)) {
                Path old = core.layout.jobDir(projectId, jobId).resolve(round.review()).normalize();
                if (old.startsWith(core.layout.roundsDir(projectId, jobId))) {
                    try {
                        Files.deleteIfExists(old);
                    } catch (IOException e) {
                        throw new UncheckedIOException("删除旧复盘失败", e);
                    }
                }
            }
            FrontmatterFile.write(file, RoundReviews.render(current, reviewed, sessionId, review));
            StorageWrites.changed(file);
            Job next = current.with(currentRounds.withList(rounds));
            core.jobs.update(next);
            core.appendEvent(next, core.event(sessionId, Actor.USER, JobEvent.Type.REVIEW_SAVED, next.status(),
                    next.status(), round.name() + " 复盘：" + review.questions().size() + " 道题", null));
            core.afterChange(projectId, sessionId, jobId);
            return file;
        });
    }
}
