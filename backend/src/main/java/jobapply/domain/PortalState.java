package jobapply.domain;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 查官网状态（C026）：最近一次查官网 {@code portal_check}、等用户核准的建议 {@code status_proposal}、核准过的官网说法
 * {@code portal_stage}。界面直接用 {@link Check} 和 {@link Proposal}（字段名就是 JSON 的键）。
 */
public record PortalState(Check check, Proposal proposal, String stage) implements JobExtra {

    public static final String CHECK = "portal_check";
    public static final String PROPOSAL = "status_proposal";
    public static final String STAGE = "portal_stage";

    /**
     * 最近一次查官网。
     *
     * @param result found / needs_login / not_found
     */
    public record Check(String result, String stage, String quote, String url, String checkedAt) {

        static Check of(Map<?, ?> map) {
            return map == null ? null : new Check(JobExtra.text(map, "result"), JobExtra.text(map, "stage"),
                    JobExtra.text(map, "quote"), JobExtra.text(map, "url"), JobExtra.text(map, "checked_at"));
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("result", result);
            map.put("stage", stage);
            map.put("quote", quote);
            map.put("url", url);
            map.put("checked_at", checkedAt);
            return map;
        }
    }

    /** 等用户核准的建议：官网说法、原文、网址、时间，以及建议改成的阶段 / 结果 / 新记的一轮（都可以为空）。 */
    public record Proposal(String stage, String quote, String url, String at, String phase, String outcome,
                           ProposedRound round) {

        static Proposal of(Map<?, ?> map) {
            if (map == null) {
                return null;
            }
            Map<?, ?> r = JobExtra.map(map, "round");
            ProposedRound round = r != null && JobExtra.text(r, "name") != null
                    ? new ProposedRound(JobExtra.text(r, "name"), JobExtra.text(r, "type"), JobExtra.text(r, "result"))
                    : null;
            return new Proposal(JobExtra.text(map, "stage"), JobExtra.text(map, "quote"), JobExtra.text(map, "url"),
                    JobExtra.text(map, "at"), JobExtra.text(map, "phase"), JobExtra.text(map, "outcome"), round);
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("stage", stage);
            map.put("quote", quote);
            map.put("url", url);
            map.put("at", at);
            map.put("phase", phase);
            map.put("outcome", outcome);
            if (round == null) {
                map.put("round", null);
            } else {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("name", round.name());
                r.put("type", round.type());
                r.put("result", round.result());
                map.put("round", r);
            }
            return map;
        }
    }

    /** 建议记的一轮：官网上的叫法、类型（{@link HiringRound#TYPES}）、结果（pending / passed / failed 或空）。 */
    public record ProposedRound(String name, String type, String result) {
    }

    static PortalState of(Map<String, Object> extra) {
        return new PortalState(Check.of(JobExtra.map(extra, CHECK)), Proposal.of(JobExtra.map(extra, PROPOSAL)),
                JobExtra.text(extra, STAGE));
    }

    public PortalState withCheck(Check next) {
        return new PortalState(next, proposal, stage);
    }

    public PortalState withProposal(Proposal next) {
        return new PortalState(check, next, stage);
    }

    public PortalState withStage(String next) {
        return new PortalState(check, proposal, next);
    }

    @Override
    public Map<String, Object> toExtra() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(CHECK, check == null ? null : check.toMap());
        map.put(PROPOSAL, proposal == null ? null : proposal.toMap());
        map.put(STAGE, stage);
        return map;
    }
}
