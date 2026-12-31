import app.pocketcalc.pet.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Exercise real compiled Kotlin inference in the same JVM as the experimental decision layer. */
public class Round4Replay {
    private static final long NOW=1700000000000L;
    private static LocalTone load(Path path) throws Exception {
        try (var stream=Files.newInputStream(path)) {
            return LocalTone.Companion.read$app_debug(stream);
        }
    }
    static String cue(ChatWatch watch, Round4Policy.Decision d, long at) {
        var petCue=watch.next(d.event(), at);
        return petCue==null?"":petCue.getId();
    }
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Decision invariant failed");
    }
    public static void main(String[] args) throws Exception {
        Path work=Path.of(args[0]), out=Path.of(args[1]);
        var exported=load(work.resolve("exported.bin"));
        var defaults=load(work.resolve("defaults.bin"));
        var candidate=new Round4Policy(defaults,Round4Policy.Mode.ROUND4);
        // Passing null inputs must be safe in these states. No access to turns or weights.
        require(candidate.decide(null,NOW,false,false,14,80).posture().equals("NORMAL"));
        require(candidate.decide(null,NOW,true,true,14,80).posture().equals("SOS"));
        require(candidate.decide(null,NOW,false,false,2,80).posture().equals("REST"));
        var scenarios=Files.readAllLines(work.resolve("cases.jsonl"));
        var timelines=Files.readAllLines(work.resolve("timelines.jsonl"));
        for(var mode:Round4Policy.Mode.values()){
            var policy=new Round4Policy(mode==Round4Policy.Mode.EXPORTED?exported:defaults,mode);
            int checked=0;
            try(var writer=Files.newBufferedWriter(out.resolve(mode.name()+".jsonl"))){
                for(var s:scenarios) {
                    var row=new JSONObject(s);
                    var turns=new ArrayList<ToneTurn>();
                    for(var value:row.getJSONArray("turns")){
                        JSONObject t=(JSONObject)value;
                        turns.add(new ToneTurn(t.getBoolean("me"),NOW-t.getLong("min_ago")*60000L,t.getString("text")));
                    }
                    boolean enabled=row.getBoolean("notices"),sos=row.getBoolean("sos");
                    var d=policy.decide(turns,NOW,enabled,sos,row.getInt("hour"),row.getInt("energy"));
                    var c=cue(new ChatWatch(),d,NOW);
                    if (!enabled||sos) require(d.mood()==null && c.isEmpty() && !d.pause());
                    if (sos) require(d.posture().equals("SOS"));
                    if (d.pause() && d.mood()==null) require(c.isEmpty());
                    int suppressed=0;
                    for(Anim a:Anim.values()){
                        var action=d.resolve(a);
                        if(action==null) suppressed++;
                        if(d.pause()) require(action==null || action==Anim.EAT || action==Anim.SLEEP || action==Anim.YAWN);
                        checked++;
                    }
                    var result=new JSONObject().put("id",row.getString("id")).put("reaction",d.posture())
                        .put("mood",d.mood()==null?"neutral":d.mood()).put("cue",c)
                        .put("reason",d.reason()).put("suppressed",suppressed);
                    writer.write(result.toString());
                    writer.newLine();
                }
            }
            // Same half-minute sampling and time window as MochiAuditEval. Only recompute on input changes.
            try(var writer=Files.newBufferedWriter(out.resolve(mode.name()+"-timeline.jsonl"))){
                for(var s:timelines){
                    var t=new JSONObject(s);
                    var turns=new ArrayList<ToneTurn>();
                    for(var value:t.getJSONArray("turns")){
                        JSONObject v=(JSONObject)value;
                        turns.add(new ToneTurn(v.getString("spk").equals("a"),
                            NOW+(long)(60000*v.getDouble("at_min")),v.getString("text")));
                    }
                    long end=0;
                    for(var value:t.getJSONArray("checkpoints"))
                        end=Math.max(end,(long)(60000*((JSONObject)value).getDouble("at_min")));
                    var watch=new ChatWatch();
                    var events=new JSONArray();
                    List<ToneTurn> previous=null;
                    Round4Policy.Decision d=null;
                    for(long delta=0;delta<=end;delta+=30000L){
                        long at=NOW+delta;
                        var active=turns.stream().filter(a->a.getAt()<=at && a.getAt()>=at-3600000L).toList();
                        if (!active.equals(previous)) {
                            d=policy.decide(active,at,true,false,14,70);
                            previous=active;
                        }
                        var c=cue(watch,d,at);
                        if(!c.isEmpty())events.put(new JSONObject().put("at_min",delta/60000.0).put("cue",c));
                    }
                    writer.write(new JSONObject().put("id",t.getString("id")).put("events",events).toString());
                    writer.newLine();
                }
            }
            System.out.println(mode+" "+checked+" animation requests, "+timelines.size()+" timelines");
        }
    }
}
