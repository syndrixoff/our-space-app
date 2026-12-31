import app.pocketcalc.pet.*;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Desktop-only experiment. No Android assets or private chat history are changed. */
final class Round4Policy {
    enum Mode { EXPORTED, DEFAULTS, ROUND4 }
    record Decision(String mood, String posture, String event, String reason, boolean pause) {
        Anim resolve(Anim requested) {
            if (pause) {
                // No idle flourish, jumping, nuzzling or heart effects. Care is still possible.
                return switch (requested) {
                    case EAT, SLEEP, YAWN -> requested;
                    default -> null;
                };
            }
            return ChatReaction.valueOf(posture).resolve(requested);
        }
    }

    private static final Pattern UNRESOLVED = Pattern.compile(
        "\\b(still (angry|upset|hurt|mad)|not (ready|okay|over|fine)|not fair|that's unfair|"
        + "stop (it|doing|talking|saying)|you (never|always|keep|lied|ignored)|don't (trust|blame|shout)|"
        + "hurts when you|you hurt me|hurt my feelings|doesn't answer|avoiding (my|the) question|"
        + "doesn't (fix|change|mean)|not enough|leave me alone|you promised|your fault|"
        + "abhi bhi (gussa|hurt|naraaz)|tum (hamesha|kabhi nahi)|jhooth|jhuth|sahi nahi|"
        + "innum (kovam|valikk)|pidikala|un mela kovam|nee eppavum)\\b"
        + "|अभी भी (गुस्सा|नाराज़)|झूठ|तुम हमेशा|मना किया|बुरा लग|मेरे सवाल का जवाब नहीं|இன்னும் கோப|சம்மதம் இல்லை|நீ எப்பவும்|பொய்");
    private static final Pattern REPAIR = Pattern.compile(
        "forgive|worked it out|we're (okay|good|fine)|we are (okay|good|fine)|all good|we talked it|"
        + "maaf kiya|ab (sab )?(theek|thik)|सुलझ|अब (सब )?ठीक|மன்னிச்ச|இப்ப சரி|ippo (seri|ok)");
    private static final Pattern AFFECTION = Pattern.compile(
        "love you|love u|miss you|i adore|hug|cuddle|pyaar|pyar|jhappi|प्यार|गले|झप्पी|காதல்|அன்பு|கட்டி|"
        + "katti|chellam|❤️|💕|🥰|🫂|😘");
    private static final Pattern APOLOGY = Pattern.compile(
        "\\b(sorry|apologize|apology|maaf|mannich[a-z]*)\\b|माफ़|माफी|மன்னி");
    private static final Pattern SKEPTICAL = Pattern.compile("🙄|😒|😤|😡|🤬|🖕");
    private static final Pattern PLAY = Pattern.compile(
        "😂|🤣|🥳|🎉|😜|😆|😄|😹|\\b(haha+|lol|hahaha+|yay+|congrats|celebrate|jeet|sirippu|jolly)\\b"
        + "|हाहा|मज़ा|जश्न|बधाई|சிரிப்பு|சந்தோஷம்");

    private record Guess(String label, double score) {
        boolean tense(double threshold) { return label.equals("tense") && score >= threshold; }
        boolean positive() { return label.equals("loving") || label.equals("cheerful"); }
    }
    private final LocalTone model;
    private final Mode mode;
    Round4Policy(LocalTone model, Mode mode) { this.model = model; this.mode = mode; }

    private Guess score(List<ToneTurn> turns) {
        var text = new StringJoiner(" ");
        for (var t: turns) {
            var prefix = t.getMine() == turns.get(0).getMine() ? "a: " : "b: ";
            text.add(prefix + Normalizer.normalize(t.getText().strip(), Normalizer.Form.NFC));
        }
        var guess = model.predict$app_debug(text.toString());
        return new Guess(guess.getFirst(), guess.getSecond());
    }

    private Decision result(String mood, String event, String reason, int hour, int energy) {
        var reaction = ChatReaction.Companion.of(mood, false, energy, hour);
        return new Decision(mood, reaction.name(), event, reason, false);
    }

    Decision decide(List<ToneTurn> turns, long now, boolean enabled, boolean sos, int hour, int energy) {
        if (sos) return new Decision(null, "SOS", null, "sos", false);
        if (!enabled) return result(null, null, "disabled", hour, energy);
        var tone = LocalTone.Companion.analyze(turns, now, () -> model);
        var base = result(tone.getMood(), tone.getEventMood(), "existing", hour, energy);
        if (mode != Mode.ROUND4) return base;
        var recent = turns.stream().filter(t -> t.getAt()<=now && t.getAt()>=now-3600000L
                && !t.getText().isBlank()).toList();
        if (recent.size()<2) return base;
        var last = recent.subList(Math.max(0,recent.size()-4),recent.size());
        if (last.stream().allMatch(t->t.getMine()==last.get(0).getMine())
                || last.stream().anyMatch(t->t.getText().length()>512)) return base;
        if ("tense".equals(base.mood())) {
            return new Decision(base.mood(),"STILL",base.event(),"strong tension",true);
        }
        var full = score(last);
        var end = last.size()==2 ? full : score(last.subList(last.size()-2,last.size()));
        boolean objection=false, skeptical=false, apology=false, repaired=false, play=false;
        var warmSpeakers = new HashSet<Boolean>();
        for (int i=0; i<last.size(); i++) {
            var t=last.get(i);
            var text=t.getText().toLowerCase(Locale.ROOT).replace('’','\'');
            if (i>=last.size()-2 && UNRESOLVED.matcher(text).find()) objection=true;
            if (i>=last.size()-2 && REPAIR.matcher(text).find()) repaired=true;
            if (PLAY.matcher(text).find()) play=true;
            if (SKEPTICAL.matcher(text).find()) skeptical=true;
            if (APOLOGY.matcher(text).find()) apology=true;
            if (AFFECTION.matcher(text).find()) warmSpeakers.add(t.getMine());
        }
        boolean mutual = warmSpeakers.size()==2;
        boolean repair = !objection && !skeptical && !end.tense(.42)
                && (mutual || repaired && !warmSpeakers.isEmpty());
        // Before four messages the candidate may only suppress lively movement.
        if (last.size()<4) {
            if (!repair && !"REST".equals(base.posture()) && (objection || full.tense(.30)
                    || skeptical && full.positive() || apology && full.tense(.20))) {
                return new Decision(null,"STILL",null,"short exchange",true);
            }
            return base;
        }
        // Weak evidence can suppress an energetic action. It never generates a fight cue.
        String reason = null;
        if (!repair) {
            if (objection) reason="recent objection";
            else if (full.tense(.24)) reason="possible tension";
            else if (end.tense(.42)) reason="tense ending";
            else if (skeptical && (full.positive() || !warmSpeakers.isEmpty())) reason="mixed signals";
            else if (apology && full.positive() && !repaired) reason="uncertain repair";
        }
        // Preserve the export's low-mood quiet behavior without asserting sadness on a weak guess.
        if (reason==null && base.mood()==null && full.label().equals("low") && full.score()>=.30) {
            reason="possible low mood";
        }
        if (reason!=null) {
            if ("REST".equals(base.posture())) return result(null,null,reason,hour,energy);
            return new Decision(null,"STILL",null,reason,true);
        }
        if ("low".equals(base.mood()) || "REST".equals(base.posture())) return base;
        boolean positiveEvidence = full.label().equals("cheerful") ? play : !warmSpeakers.isEmpty();
        if (positiveEvidence && full.positive() && (full.score()>=.45 || (repair && full.score()>=.33))
                && base.mood()==null) {
            return result(full.label(),null,"warm expression",hour,energy);
        }
        if (base.event()!=null && !repair) {
            return result(base.mood(),null,"no mutual repair",hour,energy);
        }
        return base;
    }
}
