"""Run from repo root with Python 3 and Java 17+."""
from pathlib import Path
import subprocess, tempfile
src = next(Path('.').rglob('com/jinanhealing/ceragemmacro/MacroService.java'),Path('MacroService.java')).read_text()
def section(a,b):
    i=src.index(a)
    return src[i:src.index(b,i)]
java = """
import java.util.*;
class HeatTest {
""" + section('public static final int MODE_HEAT_OFF','\n    }') + """
    }
""" + section('private static final String ID_TEMP_BTN','private static final String ID_SPEED_BTN') + """
long clock,writeAt;
int sliderDelay=2100;
int[] prior;
int reentries;
boolean heatDeviceMatches(String name){return !fault.equals("switched") && (!fault.equals("wrong") || reentries==0);}
static class Config {static Config load(HeatTest t){return new Config();}}
boolean returnToList(Config c){return true;}
AccessibilityNodeInfo findCard(Config c,String n,boolean fresh){return targetRoot();}
String collectText(AccessibilityNodeInfo n){return "사용 가능";}
boolean isNetDown(String text){return false;}
Result openDevice(Config c,String n,AccessibilityNodeInfo card){reentries++;return null;}
static class Rect {int top;}
boolean launchTarget(){return true;}
static class Result {int[][] heatPending;boolean returnWarning;
 int k; String msg;
 Result(int n){k=n;}
 Result noRetry(){return this;}
 static Result ok(String s){Result r=new Result(1);r.msg=s;return r;}
 static Result skip(String s){return new Result(0);}
 static Result fail(String s){Result r=new Result(-1);r.msg=s;return r;}
}
int netAlerts,speed,opens,commits,presses;
boolean stopRequested,sheet,batch;
String fault="";
int[] v={41,42,43,44};
int[] stored, previous;
int refreshedThumbs,sliderCalls,pendingRow,pendingGoal;
long pendingAt=-1;

String direct="";
static class ProgressArgs {float value;void putFloat(String key,float v){value=v;}}
String order="";
int reads, toggles, lagAt, actual, synced, lagReads;
 boolean behind(){return rowLag() && synced!=presses;}
 boolean rowLag(){return presses==lagAt && lagAt>0 && v[3]==50-lagAt;}
boolean fieldSample;
// 20270101_102548: four TextViews and nested SeekBar descriptions.
String[] display={"44 / 44 ℃","44 / 44 ℃","42 / 44 ℃","37 / 37 ℃"};
String[] desc={"Value, 44","Value, 44","Value, 44","Value, 37"};
static final String ID_SHEET_DONE="done";
static final int GLOBAL_ACTION_BACK=1;
class AccessibilityNodeInfo {
 static final int ACTION_CLICK=1;
 static final String ACTION_ARGUMENT_PROGRESS_VALUE="value";
 static class AccessibilityAction {
  static final AccessibilityAction ACTION_SET_PROGRESS=new AccessibilityAction();
  int getId(){return 2;}
 }
 class RangeInfo {
  float getCurrent(){return direct.equals("scale")?v[row]-10:v[row];}
  float getMin(){return direct.equals("badRange")?45:0;}
  float getMax(){return 50;}
 }
 RangeInfo getRangeInfo(){return direct.equals("unknown")?null:new RangeInfo();}
 List<AccessibilityAction> getActionList(){
  return !direct.isEmpty() && id.equals(direct.equals("outer")?HEAT_BAR:"thumb")
      ?List.of(AccessibilityAction.ACTION_SET_PROGRESS):List.of();
 }
 boolean performAction(int action,ProgressArgs args){
  if(action!=2 || !sheet || stopRequested)throw new AssertionError("bad slider action");
  sliderCalls++;
  if(direct.equals("rejected"))return false;
  if(direct.equals("switch") && row%2==0)return false;
  if(direct.equals("lateSlider") || direct.equals("lateReject") || direct.equals("moving")){
   pendingAt=clock+(direct.equals("lateSlider")?sliderDelay:direct.equals("lateReject")?900:450);
   pendingGoal=(int)args.value;pendingRow=row;
   if(direct.equals("moving")){
    v[row]+=Integer.signum(pendingGoal-v[row]);
    if(batch)Arrays.fill(v,v[row]);
   }
   return !direct.equals("lateReject");
  }
  if(direct.equals("unchanged"))return true;
  if(direct.equals("reverse")){v[row]++;return true;}
  if(direct.equals("linkLost"))netAlerts++;
  if(direct.equals("cancel")){stopRequested=true;return true;}
  previous=v.clone();
  int goal=(int)args.value;
  v[row]=direct.equals("partial")?goal+Integer.signum(v[row]-goal):goal;
  if(direct.equals("overshoot"))v[row]--;
  if(direct.equals("leak"))v[0]=40;
  if(batch)Arrays.fill(v,v[row]);
  return !direct.equals("falseChanged");
 }
 String id; int row;
 AccessibilityNodeInfo(String s,int i){id=s;row=i;}
 boolean fresh;
 boolean refresh(){
  if(direct.equals("lostControl") && id.equals("thumb"))return false;
  fresh=true;
  if(id.equals("thumb"))refreshedThumbs++;
  if(fault.equals("refreshFail") && id.equals("thumb") && presses>0)return false;
  if(row==3 && id.equals("thumb") && fault.equals("cache"))synced=presses;
  return true;
 }
 boolean isVisibleToUser(){
  return !(fault.equals("hiddenBar") && fresh && id.equals(HEAT_BAR));
 }
 boolean isEnabled(){return true;}
 boolean isCheckable(){return !fault.equals("unknown");}
 boolean isChecked(){return batch;}
 void getBoundsInScreen(Rect r){r.top=row*10;}
 String getViewIdResourceName(){return id;}
 int getChildCount(){
  if(id.equals("row"))return 4;
  if(id.equals(HEAT_BAR))return 1;
  return fault.equals("partial")?3:4;
 }
 AccessibilityNodeInfo getChild(int i){
  if(id.equals("row"))return new AccessibilityNodeInfo(new String[]{ID_TEMP_DEC,ID_TEMP_TEXT,ID_TEMP_INC,HEAT_BAR}[i],row);
  if(id.equals(HEAT_BAR))return new AccessibilityNodeInfo("thumb",row);
  return new AccessibilityNodeInfo("row",i);
 }
 String getContentDescription(){
  if(fault.equals("during") && id.equals("thumb") && row==0 && presses>0)return null;
  if(id.equals("thumb") && fault.equals("rollback") && opens>=2 && reads>4 && row==3)return "Value, 50";
  if(!id.equals("thumb")||fault.equals("missing"))return null;
  if(fault.equals("conflict")&&row==2)return "Value, 42";
  if(previous!=null && !fresh && (fault.equals("field267") || fault.equals("hiddenBar")))
   return "Value, "+previous[row];
  if(presses>0 && !fresh && (fault.startsWith("refresh") || fault.equals("localOnly")))
   return "Value, "+(v[row]==50?49:v[row]+1);
  if(fieldSample && presses==0)return desc[row];
  if(row==3 && behind() && (!fault.equals("slow") || ++lagReads<=6))return "Value, "+(v[row]+1);
  return "Value, "+v[row];
 }
 List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String key){
  return sheet?List.of(new AccessibilityNodeInfo(key,row)):List.of();
 }
 String getText(){
  if(fault.equals("refreshRace") && fresh && presses>0)return "40 / 48 ℃";
  if(fault.equals("rollback") && opens>=2 && ++reads>4 && row==3)return "32 / 50 ℃";
  if(fault.equals("stale") && ++reads>4 && row==0)return "44 / 44 ℃";
  if(fault.equals("malformed"))return "44 / 42 / 44 ℃";
  if(fault.equals("loading") && reads++<4)return null;
  if(fieldSample && presses==0)return display[row];
  if(row==3 && lagAt>0)return actual+" / "+v[row]+" ℃";
  return fault.equals("bad")?"44 / 4.5":"30 / "+v[row]+" ℃";}
 boolean performAction(int action){
  if(id.equals(ID_TEMP_BTN)){
   sheet=true; opens++;
   if(stored!=null)v=stored.clone();
   if(prior!=null && (List.of("delay","late","delay8","wrong","timeout").contains(fault)
      || (fault.equals("reopen") && reentries<commits)))v=prior.clone();
   if(prior!=null && fault.equals("old03") && reentries<2)v=prior.clone();
   if(prior!=null && ((fault.equals("partial08") && reentries<2)||fault.equals("persist08")))v=new int[]{50,50,50,37};
   if(opens>=2 && fault.equals("lost"))v[0]=32;
  }else if(id.equals(ID_TEMP_BATCH)){
   toggles++;if(!fault.equals("locked"))batch=!batch;
  }else if(id.equals(ID_SHEET_DONE)){
   if(stored!=null){
    prior=stored.clone();writeAt=clock;
    if(!fault.equals("noWrite"))stored=v.clone();
    Arrays.fill(v,-1);
   }
   commits++; sheet=fault.equals("stuck");
   if(fault.equals("net"))netAlerts++;
  }else{
   if(fault.equals("blockedButton"))return false;
   previous=v.clone();order+=row; presses++;
   if(fault.equals("stop"))stopRequested=true;
   v[row]+=id.equals(ID_TEMP_INC)?1:-1;
   if(batch || fault.equals("leak"))Arrays.fill(v,v[row]);
  }
  return true;
 }
}
AccessibilityNodeInfo targetRoot(){return new AccessibilityNodeInfo("root",0);}
AccessibilityNodeInfo findById(String id){return sheet?new AccessibilityNodeInfo(id,0):null;}
AccessibilityNodeInfo findCenteredOrVisible(String id){return sheet?null:new AccessibilityNodeInfo(id,0);}
AccessibilityNodeInfo waitFor(java.util.function.Supplier<AccessibilityNodeInfo> fn,long ms){return stopRequested?null:fn.get();}
boolean performGlobalAction(int id){if(fault.equals("exit09"))return false;sheet=false;if(fault.equals("reopen") && reentries==commits)prior=null;return true;}
void sleep(long ms){
 clock+=ms;
 if(pendingAt>=0 && clock>=pendingAt){
  pendingAt=-1;v[pendingRow]=pendingGoal;
  if(batch)Arrays.fill(v,pendingGoal);
 }
 if(sheet && prior!=null && fault.equals("delay") && clock-writeAt>=1300){v=stored.clone();prior=null;}
 if(sheet && prior!=null && fault.equals("delay8") && clock-writeAt>=8000){v=stored.clone();prior=null;}
 if(sheet && prior!=null && fault.equals("late") && clock-writeAt>=4700){v=stored.clone();prior=null;}
}
void log(String s){}
void showModePages(){}
void goToFirstPage(){}
String modeLabel(int m){return ""+m;}
int pick(int a,int b,int c){return speed<=0?a:speed==1?b:c;}
static int count;
static void check(boolean b,String label){if(!b)throw new AssertionError(label);count++;}
public static void main(String[] args){
 int[][] expected={{0,0,0,0},{44,44,44,37},{50,50,50,50},{41,42,43,50}};
 for(int i=0;i<4;i++){
  HeatTest h=new HeatTest();
  h.batch=i%2==1;
  check(h.setHeat(null,11+i).k==1 && Arrays.equals(h.v,expected[i]) && h.commits==1 && h.opens==2 && !h.sheet,"mode "+i);
  check(h.setHeat(null,11+i).k==0 && h.commits==1 && !h.sheet,"skip "+i);
 }
 check(new HeatTest().closeHeatSheet(),"09 already closed");
 for(String f:List.of("partial","bad","unknown","locked","stop","leak","lost","net","stuck")){
  HeatTest h=new HeatTest();h.fault=f;h.batch=true;
  check(h.setHeat(null,14).k==-1 && h.commits==(List.of("lost","net","stuck").contains(f)?1:0),f);
  if(List.of("partial","bad","unknown","locked").contains(f))check(h.presses==0,f+" press");
 }
 for(String s:List.of("OFF","꺼짐","0"))check(heatToken(s)==0,s);
 for(String s:List.of("9999999999999","-1","51","4.5","44 / 50","OFFSET","꺼지지 않음",""))check(heatToken(s)==-1,s);
 for(int i=0;i<4;i++){
  HeatTest h=new HeatTest();h.v=new int[]{44,44,44,37};h.fieldSample=true;
  int[] goal=i==3?new int[]{44,44,44,50}:expected[i];
  check(h.setHeat(null,11+i).k==(i==1?0:1) && Arrays.equals(h.v,goal) && h.commits==(i==1?0:1) && !h.sheet,"field "+i);
 }
 for(String fault:List.of("missing","conflict")){
  HeatTest h=new HeatTest();h.fieldSample=true;h.fault=fault;
  check(h.setHeat(null,13).k==-1 && h.presses==0 && h.commits==0,fault);
 }
 HeatTest loading=new HeatTest();loading.fault="loading";
 check(loading.setHeat(null,12).k==1,"loading");
 int[] at={1,1,1,1,1,5,2,2,3,2}, temps={40,34,34,35,32,38,38,38,38,38};
 for(String kind:List.of("persistent","cache","slow")){
  for(int d=0;d<10;d++){
   HeatTest h=new HeatTest();h.v=new int[]{50,50,50,50};h.speed=2;
   h.lagAt=at[d];h.actual=temps[d];h.fault=kind;
   int result=h.setHeat(null,12).k;
   boolean stuck=kind.equals("persistent");
   check(stuck ? result==-1 && h.presses==at[d] && h.commits==0 :
     result==1 && h.commits==1 && h.opens==2 && h.presses==31 && Arrays.equals(h.v,expected[1]),kind+" device "+(d+1)+" presses "+h.presses);
  }
  System.out.println(kind+" 10/10");
 }
 HeatTest rollback=new HeatTest();rollback.fault="rollback";
 check(rollback.setHeat(null,12).k==-1 && rollback.commits==1 && !rollback.sheet,"late rollback");
 HeatTest leak=new HeatTest();leak.fault="leak";leak.v=new int[]{50,50,50,50};
 int result=leak.setHeat(null,12).k;
 check(result==-1 && leak.commits==0 && leak.presses==1,"other rows changed, presses="+leak.presses);
 int[] readings={40,38,38,39,37,40,40,38,39,43};
 int blocked=0;
 for(int reading:readings){
  HeatTest h=new HeatTest();h.fault="localOnly";h.speed=2;h.actual=reading;h.lagAt=999;
  h.stored=new int[]{50,50,50,50};
  int k=h.setHeat(null,12).k;
  if(k==-1 && h.presses==1 && h.commits==0){blocked++;continue;}
  check(k==1 && h.presses==31 && h.opens==2 && h.commits==1 && Arrays.equals(h.stored,expected[1]),"restore");
  check(h.setHeat(null,13).k==1 && Arrays.equals(h.stored,expected[2]),"high");
  check(h.setHeat(null,12).k==1 && Arrays.equals(h.stored,expected[1]),"base again");
 }
 System.out.println("120827 blocked at first press: "+blocked+"/10");
 check(blocked==0,"local refresh discarded");
 for(String f:List.of("refreshFail","refreshRace")){
  HeatTest h=new HeatTest();h.fault=f;h.v=new int[]{50,50,50,50};
  check(h.setHeat(null,12).k==-1 && h.presses==1 && h.commits==0,f);
 }
 for(int mode=11;mode<=14;mode++){
  for(String fault:List.of("hiddenBar","refreshFail","refreshRace","during")){
   HeatTest h=new HeatTest();h.fault=fault;
   h.stored=mode<13?new int[]{50,50,50,50}:new int[]{44,44,44,37};
   int[] old=h.stored.clone();
   check(h.setHeat(null,mode).k==-1 && h.commits==0 && h.presses==1
      && Arrays.equals(old,h.stored),fault+" mode "+mode+" presses "+h.presses);
  }
 }
 // 2027-01-01 v1.0.61: time, device, mode, observed values
 int[][] records={
  {1258,1,12,50,50,50,50},
  {1258,2,12,50,50,50,50},
  {1258,3,12,50,50,50,50},
  {1258,4,12,50,50,50,50},
  {1258,5,12,50,50,50,50},
  {1258,6,12,50,50,50,50},
  {1258,7,12,50,50,50,50},
  {1258,8,12,50,50,50,50},
  {1258,9,12,50,50,50,50},
  {1258,10,12,50,50,50,50},
  {1306,1,13,44,44,44,37},
  {1306,2,13,44,44,44,37},
  {1306,3,13,44,44,44,37},
  {1306,4,13,44,44,44,37},
  {1306,5,13,44,44,44,37},
  {1306,6,13,44,44,44,37},
  {1306,7,13,44,44,44,37},
  {1306,8,13,44,44,44,37},
  {1306,9,13,44,44,44,37},
  {1306,10,13,44,44,44,37},
  {1308,1,12,50,50,50,50},
  {1308,2,12,50,50,50,50},
  {1308,3,12,50,50,50,50},
  {1308,4,12,50,50,50,50},
  {1308,5,12,50,50,50,50},
  {1308,6,12,50,50,50,50},
  {1308,7,12,50,50,50,50},
  {1308,8,12,50,50,50,50},
  {1308,10,12,50,50,50,50}
 };
 for(boolean direct:List.of(false,true))for(String kind:List.of("instant","delay","late","delay8","reopen","noWrite","timeout","wrong")){
  for(int[] rec:records){
   HeatTest h=new HeatTest();h.direct=direct?"thumb":"";h.fault=kind;h.speed=2;
   h.stored=Arrays.copyOfRange(rec,3,7);
   int m=rec[2];int[] goal=expected[m-11];
   Result r=h.setHeat(String.format(Locale.US,"MASTER V9 %02d",rec[1]),m);
   boolean ok=List.of("instant","delay","late","delay8","reopen").contains(kind);
   boolean old=kind.equals("noWrite")||kind.equals("timeout");
   check(h.commits==1 && h.presses==(direct?0:m==12?31:13) && h.sliderCalls==(direct?(m==12?4:1):0) && !h.sheet
    && Arrays.equals(h.stored,goal)!=kind.equals("noWrite")
    && (ok?r.k==1:r.k==-1)
    && (ok?r.msg.contains(kind.equals("instant")?"앱 설정 재확인":"갱신 지연"):
         r.msg.contains(old?"미반영 의심":"확인 불가")),kind+" "+Arrays.toString(rec)+r.msg);
  }
  System.out.println(direct+" "+kind+" 29/29");
 }
 for(String type:List.of("thumb","outer","falseChanged","rejected","unchanged","partial","scale","unknown","overshoot","cancel","leak")){
  for(int dev=1;dev<=10;dev++){
   HeatTest h=new HeatTest();h.direct=type;h.stored=new int[]{50,50,50,50};
   Result r=h.setHeat(null,12);
   if(List.of("cancel","overshoot","leak").contains(type)){
    check(r.k==-1 && h.commits==0 && h.presses==0 && h.sliderCalls==1,type);continue;
   }
   int buttons=List.of("scale","unknown","unchanged","rejected").contains(type)?31:type.equals("partial")?4:0;
   check(r.k==1 && h.commits==1 && h.presses==buttons && Arrays.equals(h.stored,expected[1])
    && h.sliderCalls==(List.of("scale","unknown").contains(type)?0:4),type+" "+r.msg);
  }
 }
 for(int m=11;m<=14;m++){
  HeatTest h=new HeatTest();h.direct="thumb";h.stored=h.v.clone();
  check(h.setHeat(null,m).k==1 && h.sliderCalls>0 && Arrays.equals(h.stored,expected[m-11]),"direct "+m);
 }
 for(String t:List.of("lateSlider","lateReject","moving")){
  HeatTest h=new HeatTest();h.direct=t;h.stored=new int[]{50,50,50,50};
  Result r=h.setHeat(null,12);
  check(r.k==1 && h.commits==1 && h.presses==0 && h.sliderCalls==4
   && Arrays.equals(h.stored,expected[1]),t+" presses="+h.presses+" "+r.msg);
 }
 for(String bad:List.of("reverse","cancel","linkLost","overshoot")){
  HeatTest h=new HeatTest();h.sheet=true;h.batch=false;h.direct=bad;h.v=new int[]{50,50,50,50};
  check(!h.heatDrive(3,37,false,h.v.clone()) && h.sliderCalls==1 && h.presses==0 && h.commits==0,"drive "+bad);
 }
 for(int lag:new int[]{2550,2700,3000,3600,3999,4000}){
  HeatTest h=new HeatTest();h.direct="lateSlider";h.sliderDelay=lag;h.stored=new int[]{50,50,50,50};
  Result r=h.setHeat(null,12);
  check(r.k==1 && h.commits==1 && h.presses==0 && h.sliderCalls==4
   && Arrays.equals(h.stored,expected[1]),"delay "+lag+" presses="+h.presses);
 }
 for(String kind:List.of("switched","reverse","linkLost","blockedButton")){
  HeatTest h=new HeatTest();h.direct=kind;h.fault=kind;h.stored=new int[]{44,44,44,42};
  if(kind.equals("blockedButton"))h.direct="rejected";
  Result r=h.setHeat(null,12);
  check(r.k==-1 && h.commits==0 && h.presses==0 && h.sliderCalls==(kind.equals("switched")?0:1),kind);
 }
 HeatTest invalid=new HeatTest();invalid.direct="badRange";invalid.stored=new int[]{44,44,44,37};
 check(invalid.setHeat(null,14).k==1 && invalid.sliderCalls==0 && invalid.presses==13,"range excludes current");
 HeatTest near=new HeatTest();near.direct="thumb";near.stored=new int[]{42,45,44,38};
 check(near.setHeat(null,12).k==1 && near.sliderCalls==0 && near.presses==4 && Arrays.equals(near.stored,expected[1]),"small change");
 System.out.println(count+" checks passed");
}
}
"""
java=java.replace("android.os.SystemClock.elapsedRealtime()", "clock").replace("android.os.Bundle","ProgressArgs")
if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as d:
        path=Path(d)/'HeatTest.java'
        path.write_text(java)
        subprocess.run(['java',str(path)],check=True,timeout=30)
