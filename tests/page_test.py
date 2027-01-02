"""Compile the actual page controller with deterministic UI doubles."""
from pathlib import Path
import tempfile, subprocess
src=next(Path('.').rglob('com/jinanhealing/ceragemmacro/MacroService.java'),Path('MacroService.java')).read_text()
def part(start,end):
    i=src.index(start)
    return src[i:src.index(end,i)]
code = """
import java.util.*;
class Pages {
""" + part('public static final int MODE_ON =','    /** 온열') + part('private static class ApplyPlan','private static final long READY_PLAIN_MS') + part('private java.util.Map<Integer, Result> runApplyBatch','private void applyPhase') + part('private ApplyPlan planApply','private Result stepOnce') + part('private static class Result','    @Override') + part('private Result runPages','private boolean pressPlay') + part('private boolean isScanMirror','private String[] pageTexts') + part('private static String modeText','private AccessibilityNodeInfo visibleDesc') + part('private boolean isModeCentered','private boolean scrollModePager') + part('private static String norm','private static String clean') + """
static class Config { static final int ST_SPINE=2, ST_ABD=4, ST_POWER=1; String playId="";
 Set<Integer> selSpine=new HashSet<>(), selAbd=new HashSet<>();
 int active;
 boolean effBaseSpine(int d){return (active&1)!=0;}
 boolean effBaseAbd(int d){return (active&2)!=0;}
}
static final String ID_SHEET_ITEM_TITLE="title";
AccessibilityNodeInfo list=new AccessibilityNodeInfo();
List<AccessibilityNodeInfo> items=new ArrayList<>();
AccessibilityNodeInfo findById(String id){return list;}
List<AccessibilityNodeInfo> allNodes(AccessibilityNodeInfo n){return items;}
static class Rect { int left; int centerX(){return 0;} int width(){return 0;} }
Rect screenRect(){return new Rect();}
String ID_MODE_TITLE="title";
List<AccessibilityNodeInfo> findAllExactText(String mode){return List.of(items.get(0));}
class AccessibilityNodeInfo {
 void getBoundsInScreen(Rect r){}
 List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String id){return items;}
 static final int ACTION_SCROLL_BACKWARD=1,ACTION_SCROLL_FORWARD=2;
 String text="",desc="",id="title";
 String getText(){return text;}
 String getContentDescription(){return desc;}
 String getViewIdResourceName(){return id;}
 boolean isScrollable(){return true;}
 boolean performAction(int action){if(action==1)return false;items.get(0).text="릴렉스";return true;}
 boolean isVisibleToUser(){return true;}
 boolean isEnabled(){return true;}
}
boolean applyOff=true,applyOn=true,applyRun=true,netRetryPass;
void applyPhase(Config c,List<Integer> devices,Map<Integer,ApplyState> states,int phase,boolean[] rel){
 ApplyState s=states.get(1);s.doneSteps++;s.anyOk=true;stopRequested=true;
}
String ID_PLAY="play";
boolean stopRequested, stuck, disabled, noMove;
int issues, idx, clicks, resets; boolean recover;
String[] title={"릴렉스 모드","음파 진동"}, status={"마사지 대기","마사지 대기"};
String centeredTitle(){return title[idx];}
String[] centeredPageTexts(){return new String[]{title[idx],status[idx]};}
String[] pageTexts(AccessibilityNodeInfo n){return centeredPageTexts();}
AccessibilityNodeInfo targetRoot(){return new AccessibilityNodeInfo();}
AccessibilityNodeInfo findCenteredById(String id){return disabled?null:targetRoot();}
AccessibilityNodeInfo waitFor(java.util.function.Supplier<AccessibilityNodeInfo> f,long t){return stopRequested?null:f.get();}
void goToFirstPage(){if(recover && ++resets==2)title[1]="음파 진동";idx=0;}
void showModePages(){}
void log(String s){}
void snapshot(String s){}
void confirmDialogIfAny(){}
void sleep(long ms){}
long pick(long a,long b,long c){return a;}
boolean scrollModePager(boolean b){if(!noMove)idx=1;return true;}
void swipeCarousel(boolean b){}
boolean pressPlay(AccessibilityNodeInfo n){
 clicks++;
 if(!stuck)status[idx]=status[idx].equals("마사지 대기")?"마사지 중":"마사지 대기";
 return true;
}
static int count;
static void test(boolean b){if(!b)throw new AssertionError("case "+(count+1));count++;}
Result run(String pg,boolean stop,boolean read){
 return runPages(new Config(),Arrays.asList(pg.split(",")),stop?Set.of(2):null,read);
}
public static void main(String[] args) {
 Pages titles=new Pages();titles.items.add(titles.new AccessibilityNodeInfo());
 titles.items.get(0).text="릴렉스 모드";
 test(titles.isModeCentered("릴렉스 모드"));
 test(!titles.isModeCentered("다른 모드"));
 titles.items.add(titles.new AccessibilityNodeInfo());
 test(!titles.isModeCentered("릴렉스 모드"));
 for(int mask=0;mask<4;mask++){
  Pages p=new Pages();
  for(int i=0;i<2;i++)if((mask&(1<<i))!=0)p.status[i]="마사지 중";
  test(p.run("1,2",false,true).actual==1+mask*2 && p.clicks==0);
  Result r=p.run("1,2",false,false);
  test(r.setBits==7 && p.clicks==2-Integer.bitCount(mask));
  p.clicks=0;
  test(p.run("2",true,false).clearBits==4 && p.clicks==1);
  test(p.run("2",true,false).kind==Result.SKIP && p.clicks==1);
 }
 for(int i=0;i<7;i++){
  Pages p=new Pages();
  switch(i){
   case 0:p.title[1]="LED";break;
   case 1:p.status[0]="";break;
   case 2:p.title[0]="음파 진동";break;
   case 3:p.noMove=true;break;
   case 4:p.disabled=true;break;
   case 5:p.stopRequested=true;break;
   case 6:p.status[1]="척추 스캔중";break;
  }
  test(p.run(i==1||i==2?"1":"2",false,false).kind==Result.FAIL && p.clicks==0);
 }
 Pages p=new Pages();p.stuck=true;
 Result r=p.run("1,2",false,false);
 test(r.kind==Result.FAIL && r.noRetry && p.clicks==1 && r.setBits==0);
 p.status[1]="마사지 중";
 r=p.run("2",true,false);
 test(r.kind==Result.FAIL && r.noRetry && r.clearBits==0);
 p.title[1]="LED";
 test(p.run("1,2",false,true).actual==-1);
 for(String bad:List.of("생리통 치료도움(LED)","led","생리통 치료도움")){
  Pages other=new Pages();other.title[0]=bad;
  test(other.run("1",false,false).kind==Result.FAIL && other.clicks==0);
 }
 Pages recovered=new Pages();recovered.title[1]="LED";recovered.recover=true;
 test(recovered.run("1,2",false,false).setBits==7 && recovered.clicks==2);
 for(String label:List.of("[표준]2.릴렉스","02. 릴렉스 모드","릴렉스","릴 렉 스 모드","2번 릴렉스","② 릴렉스","[2]릴렉스","(2)릴렉스","２．릴렉스"))
  test(modeRank(label,"2","릴렉스")>0);
 for(String label:List.of("12.릴렉스","2.목 어깨","2.릴렉스 플러스","생리통 치료도움(LED)","릴렉스2","3.릴렉스","2."))
  test(modeRank(label,"2","릴렉스")==0);
 Pages modes=new Pages();
 AccessibilityNodeInfo entry=modes.new AccessibilityNodeInfo();
 modes.items.add(entry);entry.desc="릴렉스 모드";entry.id="changed";
 test(modes.findSheetItem("2","릴렉스")==entry);
 modes.items.add(entry);test(modes.findSheetItem("2","릴렉스")==null);
 modes.items.remove(1);entry.desc="";entry.text="목 어깨";
 test(modes.searchSpineItem("2","릴렉스")==entry);
 modes.list=null;test(modes.findSheetItem("2","릴렉스")==null);
 System.out.println(count+" page checks passed");
 count=0;
 for(int old=0;old<4;old++)for(int goal=0;goal<4;goal++){
  Config c=new Config();c.active=old;
  if((goal&1)!=0)c.selSpine.add(1);
  if((goal&2)!=0)c.selAbd.add(1);
  ApplyPlan plan=p.planApply(c,1,true,true,true);
  int after=old;
  for(int step:plan.steps){
   if(step==MODE_OFF)after=0;
   if(step==MODE_STOP_ABD)after&=1;
   if(step==MODE_RUN){
    for(String pg:plan.startPg)after|=Integer.parseInt(pg);
   }
  }
  test(!plan.gated && after==goal && (old!=goal || plan.steps.isEmpty()));
 }
 Pages partial=new Pages();Config selected=new Config();selected.selAbd.add(1);
 Result interrupted=partial.runApplyBatch(selected,List.of(1)).get(1);
 test(interrupted.kind==Result.FAIL && interrupted.keepModified && interrupted.msg.contains("중지됨 (1/2)"));
 System.out.println(count+" plan checks passed");
}
}
"""
code=code.replace("android.os.SystemClock.elapsedRealtime()", "(System.nanoTime()/1000000L)")
with tempfile.TemporaryDirectory() as d:
    f=Path(d)/'Pages.java'
    f.write_text(code)
    subprocess.run(['java',str(f)],check=True,timeout=30)
