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
static class Config {}
static class Rect {int top;}
static class Result {
 int k;
 Result(int n){k=n;}
 Result noRetry(){return this;}
 static Result ok(String s){return new Result(1);}
 static Result skip(String s){return new Result(0);}
 static Result fail(String s){return new Result(-1);}
}
int netAlerts,speed,opens,commits,presses;
boolean stopRequested,sheet,batch;
String fault="";
int[] v={41,42,43,44};
static final String ID_SHEET_DONE="done";
static final int GLOBAL_ACTION_BACK=1;
class AccessibilityNodeInfo {
 static final int ACTION_CLICK=1;
 String id; int row;
 AccessibilityNodeInfo(String s,int i){id=s;row=i;}
 boolean isVisibleToUser(){return true;}
 boolean isEnabled(){return true;}
 boolean isCheckable(){return !fault.equals("unknown");}
 boolean isChecked(){return batch;}
 void getBoundsInScreen(Rect r){r.top=row*10;}
 int getChildCount(){return fault.equals("partial")?3:4;}
 AccessibilityNodeInfo getChild(int i){return new AccessibilityNodeInfo("row",i);}
 List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String key){
  return sheet?List.of(new AccessibilityNodeInfo(key,row)):List.of();
 }
 String getText(){return fault.equals("bad")?"44 / 4.5":"30 / "+v[row]+" ℃";}
 boolean performAction(int action){
  if(id.equals(ID_TEMP_BTN)){
   sheet=true; opens++;
   if(opens==2 && fault.equals("lost"))v[0]=32;
  }else if(id.equals(ID_TEMP_BATCH)){
   if(!fault.equals("locked"))batch=!batch;
  }else if(id.equals(ID_SHEET_DONE)){
   commits++; sheet=fault.equals("stuck");
   if(fault.equals("net"))netAlerts++;
  }else{
   presses++;
   if(fault.equals("stop"))stopRequested=true;
   v[row]+=id.equals(ID_TEMP_INC)?1:-1;
   if(batch || fault.equals("leak"))Arrays.fill(v,v[row]);
  }
  return true;
 }
}
AccessibilityNodeInfo getRootInActiveWindow(){return new AccessibilityNodeInfo("root",0);}
AccessibilityNodeInfo findById(String id){return sheet?new AccessibilityNodeInfo(id,0):null;}
AccessibilityNodeInfo findCenteredOrVisible(String id){return sheet?null:new AccessibilityNodeInfo(id,0);}
AccessibilityNodeInfo waitFor(java.util.function.Supplier<AccessibilityNodeInfo> fn,long ms){return stopRequested?null:fn.get();}
boolean performGlobalAction(int id){sheet=false;return true;}
void sleep(long ms){}
void log(String s){}
void showModePages(){}
void goToFirstPage(){}
String modeLabel(int m){return ""+m;}
int pick(int a,int b,int c){return c;}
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
 for(String f:List.of("partial","bad","unknown","locked","stop","leak","lost","net","stuck")){
  HeatTest h=new HeatTest();h.fault=f;h.batch=true;
  check(h.setHeat(null,14).k==-1 && h.commits==(List.of("lost","net","stuck").contains(f)?1:0),f);
  if(List.of("partial","bad","unknown","locked").contains(f))check(h.presses==0,f+" press");
 }
 for(String s:List.of("OFF","꺼짐","0"))check(heatToken(s)==0,s);
 for(String s:List.of("9999999999999","-1","51","4.5","44 / 50","OFFSET","꺼지지 않음",""))check(heatToken(s)==-1,s);
 System.out.println(count+" checks passed");
}
}
"""
with tempfile.TemporaryDirectory() as d:
    path=Path(d)/'HeatTest.java'
    path.write_text(java)
    subprocess.run(['java',str(path)],check=True,timeout=30)
