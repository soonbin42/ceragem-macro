"""Run production list traversal and history grouping with deterministic UI state."""
from pathlib import Path
import tempfile, subprocess
root=Path("app/src/main/java/com/jinanhealing/ceragemmacro")
if not root.exists(): root=Path(".")
s=(root/"MacroService.java").read_text()
h=(root/"FailHistory.java").read_text()
def part(a,b):
    i=s.index(a)
    return s[i:s.index(b,i)]
code=r"""
import java.util.*;
import java.util.regex.*;
import java.nio.charset.StandardCharsets;
class Field {
static final int MAX_BYTES=300000;
""" +h[h.index('private static String limitBlock'):h.index('public static synchronized void append')]+r"""
static class Config {int count=30;}
String title;
class AccessibilityNodeInfo {boolean isVisibleToUser(){return !outside;} String getText(){return title;}}
AccessibilityNodeInfo findById(String id){return title==null?null:targetRoot();}
int cursor, speed=2;
boolean stopRequested, outside;
String visibleDevices(String head){return "V9 "+cursor;}
boolean isListScreen(Config c){return !outside;}
AccessibilityNodeInfo targetRoot(){return new AccessibilityNodeInfo();}
AccessibilityNodeInfo findExactText(String name){return name.equals(visibleDevices(""))?targetRoot():null;}
AccessibilityNodeInfo containerOf(AccessibilityNodeInfo t){return t;}
boolean scrollList(boolean forward){cursor=Math.min(30,Math.max(1,cursor+(forward?1:-1)));return true;}
void swipeList(boolean f){}
int pick(int a,int b,int c){return a;}
void sleep(int ms){}
AccessibilityNodeInfo waitFor(java.util.function.Supplier<AccessibilityNodeInfo> f,long ms){return f.get();}
static class Context{}
static final String SEP="===";
static String read(Context c){
 return "[1] 끄기 · v1.0.54\n❌ MASTER V9 06 — 중지됨\n"+SEP+
        "[2] 온열 · v1.0.56\n❌ MASTER V9 06 — 설정 온도 판독 실패\n";
}
""" +part('private boolean heatDeviceMatches','private Result checkPower')+part('private AccessibilityNodeInfo searchCards','/** 기기 화면에서 뒤로')+part('private static boolean isNetDown','/** 목록의 그 기기')+h[h.index('public static String withSummary'):h.rindex('}')]+r"""
static int checks;
static void check(boolean flag){if(!flag)throw new AssertionError(checks);checks++;}
public static void main(String[] args){
 for(int i=1;i<=30;i++)for(int j=1;j<=30;j++){
  Field f=new Field();f.cursor=i;f.speed=i%3;
  check(f.searchCards(new Config(),"V9 "+j,"V9")!=null && f.cursor==j);
 }
 Field f=new Field();f.cursor=5;
 check(f.searchCards(new Config(),"V9 31","V9")==null);
 f.outside=true;check(f.searchCards(new Config(),"V9 1","V9")==null);
 check(isNetDown("MASTER V9 06 네트워크 연결안됨"));
 check(!isNetDown("MASTER V9 06 사용 가능"));
 String block=limitBlock("[온열 결과]"+ "기기🔥".repeat(60000));
 check(block.startsWith("[온열 결과]") && block.endsWith("생략)") && !block.contains("�")
     && block.getBytes(StandardCharsets.UTF_8).length<=MAX_BYTES);
 check(limitBlock("온열 기본").equals("온열 기본"));
 String report=withSummary(new Context());
 check(report.contains("# v1.0.54\n사용자 중지 기기 1건") && report.contains("# v1.0.56\n사용자 중지 기기 0건"));
 check(report.contains("- MASTER V9 06: 1번")&&!report.contains("- 중지됨:"));
 check(summarize("❌ MASTER V9 01 — 4번째 온도 조절 실패 (4칸 표시=40 / 49 ℃, 설정=49, 슬라이더=50)").contains("- 4번째 온도 조절 실패: 1번"));
 f.outside=false; check(!f.heatDeviceMatches("MASTER V9 01"));
 f.title="MASTER V9 10";check(!f.heatDeviceMatches("MASTER V9 01"));
 check(f.heatDeviceMatches("MASTER V9 10"));
 f.outside=true;check(!f.heatDeviceMatches("MASTER V9 10"));
 System.out.println(checks+" field checks passed");
}
}
"""
with tempfile.TemporaryDirectory() as d:
    path=Path(d)/"Field.java"
    path.write_text(code)
    subprocess.run(["java",str(path)],check=True,timeout=30)
