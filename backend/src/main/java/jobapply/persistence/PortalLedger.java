package jobapply.persistence;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import jobapply.domain.Actor;
import jobapply.domain.HiringRound;
import jobapply.domain.Job;
import jobapply.domain.JobEvent;
import jobapply.domain.Outcome;
import jobapply.domain.Phase;
import jobapply.domain.PortalState;

/**
 * 官网核查与状态建议（C026，{@link JobLedger} 的方法簇）：记下一次查官网，建议等用户核准或驳回。核准时按用户自己说的
 * 走已有的路（记一轮 / 结束 / 改阶段）。
 */
final class PortalLedger {

    private static final Set<String> PORTAL_RESULTS = Set.of("found", "needs_login", "not_found");
    private static final Set<String> PROPOSED_RESULTS = Set.of("pending", "passed", "failed");

    /** 核准时改阶段或结束（{@link JobLedger} 的 {@code recordStatusLocked}）。 */
    interface StatusWriter {
        Job record(String projectId, String jobId, String sessionId, Phase phase, Outcome outcome, String note);
    }

    private final LedgerCore core;
    private final CheckCycles cycles;
    private final RoundLedger rounds;
    private final StatusWriter status;

    PortalLedger(LedgerCore core, CheckCycles cycles, RoundLedger rounds, StatusWriter status) {
        this.core = core;
        this.cycles = cycles;
        this.rounds = rounds;
        this.status = status;
    }

    Job recordPortalCheck(String projectId, String jobId, String sessionId, JobLedger.PortalCheck check) {
        return core.write(() -> {
            LedgerCore.require(check, "check");
            if (check.result() == null || !PORTAL_RESULTS.contains(check.result())) {
                throw new IllegalArgumentException("result 只能是 found / needs_login / not_found");
            }
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            if (!JobLedger.alreadyApplied(current.status())) {
                throw new IllegalArgumentException("只有已投递、还没结束的申请才查官网状态，" + jobId + " 现在是 "
                        + current.status().label());
            }
            PortalState.ProposedRound round = normalizedRound(current, check.proposal());
            String now = core.now();
            String stage = blankToNull(check.stage());
            String quote = blankToNull(check.quote());
            String url = blankToNull(check.url());
            PortalState.Proposal proposal = proposal(current, check.proposal(), round, stage, quote, url, now);
            PortalState portal = current.portal().withCheck(new PortalState.Check(check.result(), stage, quote, url, now));
            Job next = current;
            if ("found".equals(check.result())) {
                // 查到了：建议和现在不一样时等用户核准，没有变化时清掉旧建议；要登录、没找到时旧建议和查看日期都不动
                portal = portal.withProposal(proposal);
                var schedule = current.schedule().withChecked(now);
                if (!schedule.pinned()) {
                    schedule = schedule.withNextDate(cycles.nextFromToday(projectId));
                }
                next = next.with(schedule);
            }
            next = next.with(portal);
            String said = "官网（" + check.result() + "）：" + described(stage, quote);
            JobEvent event = core.event(sessionId, Actor.AGENT, JobEvent.Type.STATUS_CHECKED, current.status(),
                    current.status(), said, null);

            core.jobs.update(next);
            core.appendEvent(next, event);
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    Job approveProposal(String projectId, String jobId, String sessionId) {
        return core.write(() -> {
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            PortalState.Proposal proposal = pendingProposal(current);
            String stage = proposal.stage();
            String note = "核准官网状态：" + (stage == null ? "" : stage)
                    + (proposal.quote() == null ? "" : "「" + proposal.quote() + "」");
            if (proposal.round() != null) {
                Map<String, String> fields = new LinkedHashMap<>();
                fields.put("name", proposal.round().name());
                fields.put("type", proposal.round().type());
                fields.put("result", proposal.round().result());
                fields.put("result_source", "portal");
                rounds.recordRoundLocked(projectId, jobId, sessionId, null, fields, note);
            } else if (proposal.outcome() != null) {
                status.record(projectId, jobId, sessionId, null, Outcome.of(proposal.outcome()), note);
            } else if (proposal.phase() != null) {
                status.record(projectId, jobId, sessionId, Phase.of(proposal.phase()), null, note);
            }
            Job reloaded = core.jobs.load(projectId, jobId);
            Job next = reloaded.with(reloaded.portal().withProposal(null).withStage(stage));
            core.jobs.update(next);
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    Job rejectProposal(String projectId, String jobId, String sessionId) {
        return core.write(() -> {
            core.requireProjectAndSession(projectId, sessionId);
            Job current = core.jobs.load(projectId, jobId);
            PortalState.Proposal proposal = pendingProposal(current);
            Job next = current.with(current.portal().withProposal(null));
            JobEvent event = core.event(sessionId, Actor.USER, JobEvent.Type.STATUS_CHECKED, current.status(),
                    current.status(), "驳回官网状态建议：" + described(proposal.stage(), proposal.quote()), null);

            core.jobs.update(next);
            core.appendEvent(next, event);
            core.afterChange(projectId, sessionId, jobId);
            return next;
        });
    }

    private static PortalState.Proposal pendingProposal(Job job) {
        PortalState.Proposal proposal = job.portal().proposal();
        if (proposal == null) {
            throw new IllegalArgumentException(job.id() + " 没有待核准的官网状态");
        }
        return proposal;
    }

    /**
     * 校验建议的那一轮：要有 name、type 合法、结果合法；和已有轮次一样（同名同类型、结果没变）的当作没有，返回 null。
     */
    private static PortalState.ProposedRound normalizedRound(Job job, JobLedger.Proposal proposal) {
        if (proposal == null || proposal.round() == null
                || proposal.round().values().stream().noneMatch(v -> v != null && !v.isBlank())) {
            return null;
        }
        String name = blankToNull(proposal.round().get("name"));
        String type = blankToNull(proposal.round().get("type"));
        String result = blankToNull(proposal.round().get("result"));
        if (name == null) {
            throw new IllegalArgumentException("round 要有 name（官网上这一轮的叫法）");
        }
        if (type == null || !HiringRound.TYPES.contains(type)) {
            throw new IllegalArgumentException("round.type 只能是 "
                    + String.join(" / ", HiringRound.TYPES.stream().sorted().toList()));
        }
        if (result != null && !PROPOSED_RESULTS.contains(result)) {
            throw new IllegalArgumentException("round.result 只能是 pending / passed / failed");
        }
        boolean known = job.rounds().list().stream().anyMatch(r -> r.name().equalsIgnoreCase(name)
                && r.type().equals(type) && (result == null || result.equals(r.result())));
        return known ? null : new PortalState.ProposedRound(name, type, result);
    }

    /**
     * 校验建议，和现在一样的（同一阶段、没有轮次和结果；或者同名同类型、结果没变的已有轮次）当作没有变化，返回 null。
     * 结果不能是用户自己记的（投递失败 / 不投了）、ghosted、not_submitted；阶段只能往投递后的阶段改，结束用结果。
     */
    private static PortalState.Proposal proposal(Job job, JobLedger.Proposal proposal, PortalState.ProposedRound round,
                                                 String stage, String quote, String url, String at) {
        if (proposal == null || proposal.empty()) {
            return null;
        }
        Outcome outcome = proposal.outcome();
        if (outcome != null && (outcome.userMarked() || outcome == Outcome.GHOSTED || outcome == Outcome.NOT_SUBMITTED)) {
            throw new IllegalArgumentException("官网建议的结果只能是 rejected / accepted / declined / withdrawn / posting_closed");
        }
        Phase phase = proposal.phase();
        if (phase == Phase.PREP || phase == Phase.CLOSED) {
            throw new IllegalArgumentException("phase 只能是 screening / assessment / interview / offer（结束用 outcome）");
        }
        if (phase == job.status().phase()) {
            phase = null;
        }
        if (phase == null && outcome == null && round == null) {
            return null;
        }
        return new PortalState.Proposal(stage, quote, url, at, phase == null ? null : phase.value(),
                outcome == null ? null : outcome.value(), round);
    }

    private static String described(String stage, String quote) {
        String text = (stage == null ? "" : stage) + (stage != null && quote != null ? " · " : "")
                + (quote == null ? "" : quote);
        return text.isEmpty() ? "（没有内容）" : text;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
