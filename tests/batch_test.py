"""Exercise the production run queue against controlled device responses."""
import subprocess, tempfile, sys
from pathlib import Path
src=next(Path('.').rglob('com/jinanhealing/ceragemmacro/MacroService.java'),Path('MacroService.java')).read_text()
def part(a,b):
    i=src.index(a)
    return src[i:src.index(b,i)]
code="""import java.util.*;
import java.text.SimpleDateFormat;
class MacroService {
""" + part('public static final int MODE_ON =','    /** 온열') + part('private static class Result','    @Override') + part('private String runAll','private List<Integer> devicesFor') + """
static class MainActivity{static String lastIssueReport;}
static class Config {
 int speed=1,selSpine,selAbd;
 boolean speedPending=true;
 List<Integer> diffDevs=List.of();
 Map<Integer,Integer> status=new TreeMap<>();
 static final int ST_ALL=7;
 static Config load(MacroService s){return new Config();}
 String deviceName(int d){return "D"+d;}
 List<String> pagesFor(int dev){return List.of("1");}
 static void setDiffDevs(Object...args){}
 static void updateStatus(Object...args){}
 static void setSpeedPending(Object...args){}
 static void baselineAdd(Object...args){}
 static void baselineSet(Object...args){}
 static void baselineKeepSelected(Object...args){}
}
class ApplyPlan{List<String> startPg=new ArrayList<>();}
class ApplyState{ApplyPlan plan;boolean onPressed;long onAt;}
boolean stopRequested,netInlineUsed,netRetryPass;
int speed,netAlerts,issues,diagAlwaysSnap;
StringBuilder diag=new StringBuilder();
String relaunchReason,trace="",scenario;
void log(String s){}
void toast(String s){}
void snapshot(String s){}
void recordFailHistory(Object...args){}
String modeTitle(int m){return ""+m;}
String modeLabel(int m){return ""+m;}
String buildReport(String s){return s;}
String saveIssueReport(String s){return null;}
String finishCheck(Object...args){return "";}
boolean isHeatMode(int m){return m>=11;}
boolean returnToList(Config c){return true;}
List<Integer> devicesFor(Config c,int m){return List.of(1,2,3);}
Map<Integer,Result> runApplyBatch(Config c,List<Integer> ds){
 return Map.of(1,Result.ok("ok"),2,Result.skip("skip"),3,Result.fail("fail"));
}
Result stepOnce(Config c,int m,String n,boolean rel,int d,List<String> pg){
 trace+="P"+d;
 return scenario.equals("powerFail")?Result.fail("power").noRetry():Result.ok("on");
}
Result runStartLadder(Config c,ApplyState s,int d,String n,boolean[] rel){
 trace+="R"+d;return Result.ok("started");
}
Result finalHeatCheck(String n,int m,Result r,boolean fresh){throw new AssertionError();}
Result doDevice(Config c,int m,String n,boolean rel,int d){
 boolean first=trace.isEmpty();trace+=d;
 if(first && scenario.equals("retry"))return Result.fail("fail");
 if(d==3 && scenario.equals("stopLast"))stopRequested=true;
 if(first && scenario.equals("stop"))stopRequested=true;
 if(first && scenario.equals("skip"))return Result.skip("skip");
 if(first && scenario.equals("blocked"))return Result.fail("fail").noRetry();
 if(first && scenario.startsWith("power"))return Result.fail("전원이 꺼져 있음 — 먼저 켜기").expected();
 if(!netRetryPass && ((scenario.equals("powerQueue") && d==2) || (scenario.equals("network") && d==1)))return Result.deferredResult("net");
 return Result.ok("ok");
}
static void check(String name,int mode,String expected,int ok,int skip,int fail){
 MacroService h=new MacroService();h.scenario=name;
 String summary=h.runAll(mode);
 if(!expected.equals(h.trace)||!summary.contains("성공 "+ok+" · 건너뜀 "+skip+" · 실패 "+fail))throw new AssertionError(name+h.trace+summary);
 if(name.startsWith("stop")&&!summary.contains("⏹"))throw new AssertionError(summary);
 if(name.equals("blocked")&&!summary.contains("파일 저장 실패"))throw new AssertionError(summary);
 System.out.println(name+" "+h.trace+" "+ok+"/"+skip+"/"+fail);
}
public static void main(String[] args){
 check("normal",2,"123",3,0,0);
 check("skip",1,"123",2,1,0);
 check("network",2,"1231",3,0,0);
 check("retry",2,"1123",3,0,0);
 check("blocked",11,"123",2,0,1);
 check("stopLast",2,"123",3,0,0);
 check("stop",2,"1",1,0,0);
 check("power",2,"1P123R1",3,0,0);
 check("powerQueue",2,"1P123R12",3,0,0);
 check("powerFail",2,"1P123",2,0,1);
 check("apply",8,"",1,1,1);
 System.out.println("11 queue checks passed");
}
}
"""
code=code.replace("android.os.SystemClock.elapsedRealtime()", "(System.nanoTime()/1000000L)")
if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as d:
        f=Path(d)/"MacroService.java"
        f.write_text(code)
        subprocess.run(["java",str(f)],check=True,timeout=30)
