package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;
import com.example.platform.creative.CreativeProposalService;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import com.example.platform.operation.application.TimelineBatchCommand.Binding;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.*;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Inference proposes one field. Validation, target resolution and version transitions are owned by the editor. */
@Service
public class ProposalConversation {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalPrompt", requiredProperties={"expectedVersion","baseRevisionId","text"})
    public record Prompt(UUID proposalId,int expectedVersion,String baseRevisionId,String selectedClipId,String text) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalSuggestion", requiredProperties={"status","message","expectedVersion","inference"})
    public record Suggestion(String status,String message,UUID proposalId,int expectedVersion,CreativeProposalDraft draft,
                             Usage inference) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalUsage", requiredProperties={"elapsedMillis"})
    public record Usage(long elapsedMillis,Integer inputTokens,Integer outputTokens) {}
    private record Choice(String name,CreativeProposalDraft.Field field,String keyTime) {}
    private final CreativeProposalService proposals;
    private final LocalProposalInference model;
    private final ObjectMapper json;
    public ProposalConversation(CreativeProposalService proposals,LocalProposalInference model,ObjectMapper json) {
        this.proposals=proposals; this.model=model; this.json=json;
    }
    public Suggestion suggest(String tenant,String project,Prompt input) {
        if (input.text()==null || input.text().isBlank() || input.text().length()>1200) throw new IllegalArgumentException("Enter up to 1200 characters of editing intent");
        var context=proposals.discover(tenant,project);
        if (!context.revisionId().equals(input.baseRevisionId())) throw changed();
        CreativeProposalDraft draft=null;
        List<CreativeProposalService.Target> targets=context.targets();
        if (input.proposalId()!=null) {
            var latest=proposals.history(tenant,project,input.proposalId()).getFirst();
            if (latest.version()!=input.expectedVersion() || !latest.draft().baseRevisionId().equals(context.revisionId())
                    || !latest.draft().baseContentHash().equals(context.contentHash())) throw changed();
            draft=latest.draft();
            if (draft.storyboard()!=null) throw new IllegalArgumentException("Open the storyboard to review its occurrence selections");
            List<String> ids=draft.placements()!=null?draft.placements().stream().map(Binding::clipId).toList()
                    :List.of(draft.split().placement().clipId());
            targets=targets.stream().filter(t -> ids.contains(t.placement().clipId())).toList();
        } else if (input.expectedVersion()!=0) throw changed();
        if (input.selectedClipId()!=null) targets=targets.stream().filter(t -> input.selectedClipId().equals(t.placement().clipId())).toList();
        var choices=new ArrayList<Choice>();
        if (draft==null || draft.split()!=null) choices.add(new Choice("时间线切分",null,null));
        else if (targets.size()==1) {
            var use=proposals.resolveForSuggestion(tenant,project,input.proposalId(),input.expectedVersion());
            var clipId=targets.getFirst().placement().clipId();
            int featherChannels = 0;
            Set<MediaTime> times = new TreeSet<>();
            boolean ambiguous = false;
            for (var op:use.operations()) {
                if (!clipId.equals(op.target().clipId())) continue;
                if (op.definitionId().equals(OperationDefinition.V3.SET_VIDEO_TRANSFORM.definitionId().value()))
                    choices.add(new Choice("水平位置",CreativeProposalDraft.Field.POSITION_X_MICROS,null));
                if (op.definitionId().equals(OperationDefinition.V3.SET_PICTURE_CHANNELS.definitionId().value())) {
                    for (var channel:json.valueToTree(op.parameters()).path("channels")) if ("MASK_FEATHER".equals(channel.path("property").asText())) {
                        if (++featherChannels > 1) ambiguous = true;
                        var keys = channel.path("keys");
                        for (int i = 0; i < keys.size(); i++) {
                            String time = keys.get(i).path("time").asText();
                            if (!times.add(MediaTime.parse(time))) ambiguous = true;
                            String name = i == keys.size()-1 ? "最后羽化关键帧" : i == 0 ? "首个羽化关键帧"
                                    : middleKey(Integer.toString(i+1));
                            choices.add(new Choice(name, CreativeProposalDraft.Field.MASK_FEATHER_KEY_MICROS, time));
                        }
                    }
                }
            }
            if (ambiguous) choices.removeIf(c -> c.field() == CreativeProposalDraft.Field.MASK_FEATHER_KEY_MICROS);
        }
        var response=model.infer(input.text(),choices.stream().map(Choice::name).toList());
        if (!proposals.discover(tenant,project).revisionId().equals(context.revisionId())) throw changed();
        if (input.proposalId()!=null) {
            var state=proposals.outcome(tenant,project,input.proposalId());
            if (state.closed() || state.acceptedVersion()!=null || state.currentVersion()!=input.expectedVersion()) throw changed();
        }
        var matching = choices.stream().filter(c -> c.name().equals(response.action())).toList();
        if ("不支持".equals(response.action())) return result(input,"UNSUPPORTED","当前操作无法表达这项修改。",null,response);
        boolean grounded = targets.size()==1 && matching.size()==1 && response.value()!=null
                && (matching.getFirst().field()==null
                    ? statedSplit(input.text(), response.value(), context.targets().indexOf(targets.getFirst()) + 1)
                    : statedPercent(input.text(), response.value(), response.action()));
        if (!grounded)
            return result(input,"CLARIFY","请选择一个画面，说明要修改的参数及百分数或切分秒数。",null,response);
        var op=matching.getFirst();
        var target=targets.getFirst().placement();
        CreativeProposalDraft candidate;
        try {
            if (op.field()==null) {
                var seconds=response.value().stripTrailingZeros();
                if (seconds.scale()>6 || seconds.signum()<0 || seconds.compareTo(BigDecimal.valueOf(86400))>0)
                    throw new IllegalArgumentException("Unsupported split time");
                String time=seconds.movePointRight(6).toBigIntegerExact()+"/1000000";
                var point=MediaTime.parse(time);
                if (point.compareTo(MediaTime.parse(targets.getFirst().start()))<=0 || point.compareTo(MediaTime.parse(targets.getFirst().end()))>=0)
                    throw new IllegalArgumentException("Split time outside selected placement");
                candidate=new CreativeProposalDraft(draft==null?"Split "+target.clipId():draft.title(),"main",context.revisionId(),context.contentHash(),
                        null,new CreativeProposalDraft.Split(target,time,new CreativeProposalDraft.SplitSource(
                                response.promptDigest(),LocalProposalInference.TEMPERATURE,LocalProposalInference.TOKEN_LIMIT,input.expectedVersion(),time)),List.of());
            } else {
                int micros=response.value().movePointRight(4).intValueExact();
                var replacement=new CreativeProposalDraft.Adjustment(target.clipId(),op.field(),op.keyTime(),micros);
                var edits=new ArrayList<>(draft.adjustments());
                int slot = edits.size();
                for (int i = 0; i < edits.size(); i++) {
                    var edit = edits.get(i);
                    if (!edit.clipId().equals(target.clipId()) || edit.field() != op.field()) continue;
                    if (op.keyTime() != null && MediaTime.parse(edit.keyTime()).compareTo(MediaTime.parse(op.keyTime())) != 0) continue;
                    if (slot != edits.size()) throw new IllegalArgumentException("Duplicate adjustment");
                    slot = i;
                }
                if (slot == edits.size()) edits.add(replacement);
                else edits.set(slot, replacement);
                candidate=new CreativeProposalDraft(draft.title(),draft.refId(),draft.baseRevisionId(),draft.baseContentHash(),draft.placements(),null,edits);
            }
        } catch (ArithmeticException | IllegalArgumentException outside) {
            return result(input,"CLARIFY","数值超出所选画面的可用范围，请修改。",null,response);
        }
        return result(input,"SUGGESTED",op.name()+" → "+response.value().toPlainString()+(op.field()==null?" 秒":"%"),candidate,response);
    }

    // Each pattern consumes the whole request. An ordinal identifies a placement, never a time.
    private static final String POINT = "(?<point>[0-9]++(?:\\.[0-9]++)?)\\s*+";
    private static final String ORDINAL = "(?<clip>[1-9][0-9]*+)";
    private static final Pattern ENGLISH_SPLIT = Pattern.compile(
            "(?:please\\s++)?(?:(?:split|cut)\\s++(?:the\\s++clip\\s++|clip\\s++" + ORDINAL + "\\s++)?at\\s++)?"
            + POINT + "(?:seconds?|s|秒)[.!]?", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHINESE_SPLIT = Pattern.compile(
            "(?:请\\s*+)?(?:在\\s*+)?(?:第\\s*+" + ORDINAL + "\\s*+个?片段\\s*+"
            + "(?:的|[，,]\\s*+(?:在\\s*+)?)?)?\\s*+(?:切分时间为\\s*+)?"
            + POINT + "秒(?:\\s*+(?:处\\s*+)?(?:切开|切分|剪开|切一刀|切))?[。！!]?");

    static boolean statedSplit(String text, BigDecimal seconds, int selectedOrdinal) {
        String request = text.strip();
        var match = ENGLISH_SPLIT.matcher(request);
        if (!match.matches()) {
            match = CHINESE_SPLIT.matcher(request);
            if (!match.matches()) return false;
        }
        String clip = match.group("clip");
        return (clip == null || clip.equals(Integer.toString(selectedOrdinal)))
                && new BigDecimal(match.group("point")).compareTo(seconds) == 0;
    }

    private static String middleKey(String ordinal) {
        return "第" + ordinal + "个羽化关键帧";
    }

    private static final String NUMBER = "-?[0-9]++(?:\\.[0-9]++)?";
    private static final Pattern PERCENT = Pattern.compile(
            "(?:(?:请\\s*+)?(?:把|将)?\\s*+(?<field>水平位置|位置|第\\s*+(?<key>[1-9][0-9]{0,8}+)\\s*+个羽化关键帧|(?:末帧|首帧|首个|最后(?:一个)?)羽化(?:关键帧)?)"
            + "\\s*+(?:设为|设置为|调至|调整为|改成|改为|调到)\\s*+"
            + "|(?:please\\s++)?set\\s++(?:the\\s++)?(?<english>horizontal position|(?:first|last) feather keyframe)\\s++to\\s++)"
            + "(?:百分之\\s*+(?<prefix>" + NUMBER + ")|(?<suffix>" + NUMBER + ")\\s*+(?:[%％]|percent))[。.！!]?",
            Pattern.CASE_INSENSITIVE);

    // Match one complete assignment, independently of the action proposed by inference.
    static boolean statedPercent(String text, BigDecimal value, String action) {
        var match = PERCENT.matcher(text.strip());
        if (!match.matches()) return false;
        String field = match.group("field");
        if (field == null) field = match.group("english").toLowerCase(Locale.ROOT);
        String target = match.group("key") != null ? middleKey(match.group("key")) : switch (field) {
            case "水平位置", "位置", "horizontal position" -> "水平位置";
            case "first feather keyframe" -> "首个羽化关键帧";
            case "last feather keyframe" -> "最后羽化关键帧";
            default -> field.startsWith("首") ? "首个羽化关键帧" : "最后羽化关键帧";
        };
        var number = match.group("prefix") == null ? match.group("suffix") : match.group("prefix");
        return target.equals(action) && new BigDecimal(number).compareTo(value) == 0;
    }

    private static Suggestion result(Prompt input,String status,String message,CreativeProposalDraft draft,LocalProposalInference.Answer answer) {
        return new Suggestion(status,message,input.proposalId(),input.expectedVersion(),draft,new Usage(answer.elapsedMillis(),answer.inputTokens(),answer.outputTokens()));
    }
    private static ResponseStatusException changed() { return new ResponseStatusException(HttpStatus.CONFLICT,"Proposal or timeline changed; retain the draft and ask again"); }
}
