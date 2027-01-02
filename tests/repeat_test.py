"""Replay two complete runs using production queue, target selection and heat controller."""
import batch_test as queue
import heat_test as heat
import tempfile, subprocess
from pathlib import Path
s=queue.code.replace('int speed=1,selSpine,selAbd;', '''static boolean all; int speed=2,count=10;
 Set<Integer> selSpine=all?Set.of(1,2,3,4,5,6,7,8,9,10):Set.of(6,7,8),selAbd=all?selSpine:Set.of(8,9,10);
 boolean modified(int d){return false;}''')
s=s.replace('List<Integer> devicesFor(Config c,int m){return List.of(1,2,3);}',queue.part("private List<Integer> devicesFor","private static String modeTitle"))
s=s[:s.index('Result finalHeatCheck(')]+"""
Map<Integer,HeatTest> beds=new TreeMap<>();
Result doDevice(Config c,int mode,String name,boolean rel,int d){
 trace+=d+",";
 HeatTest bed=beds.get(d);
 if(mode<11 || mode>14 || bed==null)throw new AssertionError("wrong target "+d);
 HeatTest.Result result=bed.setHeat(null,mode);
 return convertResult(result);
}
Result convertResult(HeatTest.Result result){
 Result r=result.k==1?Result.ok(result.msg):result.k==0?Result.skip("same"):Result.fail(result.msg).noRetry();
 r.heatPending=result.heatPending;r.returnWarning=result.returnWarning;return r;
}
Result finalHeatCheck(String name,int mode,Result r,boolean fresh){
 int d=Integer.parseInt(name.substring(1));trace+="F"+d+",";
 HeatTest.Result prior=HeatTest.Result.fail(r.msg);prior.heatPending=r.heatPending;
 return convertResult(beds.get(d).finalHeatCheck(name,mode,prior,fresh));
}
static int checks;
static void check(boolean ok,String msg){if(!ok)throw new AssertionError(msg);checks++;}
void twice(String fault){
 for(int d=6;d<=10;d++){
  HeatTest h=new HeatTest();h.v=new int[]{44,44,44,37};h.fieldSample=true;
  h.fault=fault.equals("mixed")?(d==8?"missing":""):fault;
  beds.put(d,h);
 }
 for(int round=1;round<=2;round++){
  trace="";
  String report=runAll(13);
  check(trace.equals("6,7,8,9,10,"),trace);
  int fail=0;
  for(int d=6;d<=10;d++){
   HeatTest h=beds.get(d);
   boolean blocked=List.of("missing","conflict").contains(h.fault);
   if(blocked)fail++;
   int[] expected=blocked?new int[]{44,44,44,37}:new int[]{50,50,50,50};
   check(Arrays.equals(h.v,expected)&&!h.sheet&&h.commits==(blocked?0:1)
      && h.presses==(blocked?0:13)&&h.toggles==(blocked?0:1)
      && h.opens==round+(blocked?0:1),fault+" round "+round+" bed "+d);
  }
  String counts="성공 "+(round==1?5-fail:0)+" · 건너뜀 "+(round==2?5-fail:0)+" · 실패 "+fail;
  check(report.contains(counts),report);
  System.out.println(fault+" #"+round+" "+trace+" "+counts);
 }
}
void video(){
 Config.all=true;
 int[] at={1,1,1,1,1,5,2,2,3,2}, temps={40,34,34,35,32,38,38,38,38,38};
 for(int d=1;d<=10;d++){
  HeatTest h=new HeatTest();h.speed=2;h.stored=new int[]{50,50,50,50};
  h.actual=temps[d-1];h.lagAt=at[d-1];h.fault=d%2==0?"slow":"cache";
  beds.put(d,h);
 }
 int[][] goals={{44,44,44,37},{44,44,44,50},{50,50,50,50},{0,0,0,0}};
 int step=0;
 for(int mode:List.of(12,14,13,11)){
  for(int round=1;round<=2;round++){
   trace="";
   String report=runAll(mode);
   check(trace.equals("1,2,3,4,5,6,7,8,9,10,"),trace);
   check(report.contains(round==1?"성공 10 · 건너뜀 0 · 실패 0":"성공 0 · 건너뜀 10 · 실패 0"),report);
   for(HeatTest h:beds.values()){
    check(Arrays.equals(h.stored,goals[step]) && Arrays.equals(h.v,h.stored)
      && !h.sheet && h.commits==step+1 && h.opens==step*3+round+1,"storage "+mode);
    if(mode==12)check(h.order.equals("3".repeat(13)+"2".repeat(6)+"1".repeat(6)+"0".repeat(6)),h.order);
   }
   System.out.println("10 beds mode "+mode+" round "+round+" verified "+Arrays.toString(goals[step]));
  }
  step++;
 }
}
void cycles(String fault,boolean direct){
 Config.all=true;
 int[] base={44,44,44,37},high={50,50,50,50};
 for(int d=1;d<=10;d++){
  HeatTest h=new HeatTest();h.stored=base.clone();h.direct=direct?"thumb":"";h.fault=fault;beds.put(d,h);
 }
 for(int round=0;round<10;round++){
  for(int mode:List.of(12,13,12)){
   boolean skip=mode==12 && beds.get(1).commits==2*round;
   int[] goal=mode==13?high:base;
   for(HeatTest h:beds.values()){
    h.speed=round%3;h.order="";
    check(Arrays.equals(h.stored,mode==13||skip?base:high),"initial");
   }
   trace="";
   String report=runAll(mode);
   check(trace.equals("1,2,3,4,5,6,7,8,9,10,"),trace);
   check(report.contains(skip?"성공 0 · 건너뜀 10 · 실패 0":"성공 10 · 건너뜀 0 · 실패 0"),report);
   for(HeatTest h:beds.values()){
    int commits=2*round+(skip?0:mode==13?1:2);
    check(h.commits==commits && h.opens==2*commits+round+1 && h.toggles==commits
      && h.batch==(mode==13) && !h.sheet && Arrays.equals(goal,h.stored)
      && Arrays.equals(h.v,goal) && h.order.length()==(skip||direct?0:mode==13?13:31) && h.sliderCalls==(direct?5*round+(skip?0:mode==13?1:5):0),"cycle "+round);
   }
  }
 }
 System.out.println(fault+" direct="+direct+" 10 cycles x 10 beds: 100 unchanged, 100 high, 100 restored");
}
void field267(String fault){
 Config.all=true;
 int[] actual={40,38,38,39,37,40,40,38,39,43};
 int[][] goals={{44,44,44,37},{44,44,44,50},{50,50,50,50},{0,0,0,0}};
 for(int d=1;d<=10;d++){
  HeatTest h=new HeatTest();h.stored=new int[]{50,50,50,50};
  h.actual=actual[d-1];h.lagAt=999999;h.fault=fault;h.speed=2;
  beds.put(d,h);
 }
 int step=0;
 for(int cycle=0;cycle<10;cycle++){
  int i=0;
  for(int mode:List.of(12,14,13,11)){
   for(HeatTest h:beds.values()){h.refreshedThumbs=0;h.order="";}
   trace="";
   String report=runAll(mode);
   check(trace.equals("1,2,3,4,5,6,7,8,9,10,"),trace);
   check(report.contains("성공 10 · 건너뜀 0 · 실패 0"),report);
   step++;
   for(HeatTest h:beds.values()){
    check((fault.equals("reopen")?h.reentries==step:h.refreshedThumbs>0) && Arrays.equals(h.stored,goals[i])
      && Arrays.equals(h.v,h.stored) && h.commits==step && h.opens==step*(fault.equals("reopen")?3:2) && !h.sheet,
      "device storage "+step);
    if(mode==14)check(h.order.equals("3".repeat(13)),"abdomen only");
   }
   i++;
  }
 }
 System.out.println(fault+": 4 modes x 10 devices x 10 cycles, 400 saves verified");
}
void sliderMatrix(String route){
 Config.all=true;
 int[] high={50,50,50,50};
 int[][] goals={{44,44,44,37},{44,44,44,50},high,{0,0,0,0}};
 int[] modes={12,14,13,11};
 for(int d=1;d<=10;d++){
  HeatTest h=new HeatTest();h.direct=route;h.stored=high.clone();h.speed=d%3;
  beds.put(d,h);
 }
 for(int cycle=0;cycle<10;cycle++)for(int i=0;i<4;i++){
  for(HeatTest h:beds.values()){h.sliderCalls=h.presses=0;h.order="";}
  trace="";
  String report=runAll(modes[i]);
  check(trace.equals("1,2,3,4,5,6,7,8,9,10,") && report.contains("성공 10 · 건너뜀 0 · 실패 0"),route+report);
  for(HeatTest h:beds.values()){
   int commands=i==0?4:1;
   int steps=i==0?(cycle==0?31:169):i==1?13:i==2?6:50;
   int buttons=switch(route){
    case "rejected","unknown","unchanged","lostControl" -> steps;
    case "partial" -> commands;
    case "switch" -> i==0?(cycle==0?12:88):i==2?6:0;
    default -> 0;
   };
   check(h.sliderCalls==(List.of("unknown","lostControl").contains(route)?0:commands) && h.presses==buttons
    && h.commits==cycle*4+i+1 && h.opens==2*h.commits && !h.sheet
    && Arrays.equals(h.stored,goals[i]) && Arrays.equals(h.v,goals[i]),
    route+" "+i+" calls="+h.sliderCalls+" buttons="+h.presses+" saved="+Arrays.toString(h.stored));
  }
 }
 System.out.println(route+" 4 modes x 10 devices x 10 cycles verified");
}
public void field269(int mode,boolean persist){
 Config.all=true;
 for(int d=1;d<=10;d++){
  HeatTest h=new HeatTest();h.stored=mode==13?new int[]{44,44,44,37}:new int[]{50,50,50,50};
  h.speed=2;h.fault=mode==13?(d==3?"old03":""):(d==8?(persist?"persist08":"partial08"):d==9?"exit09":"");
  beds.put(d,h);
 }
 String report=runAll(mode);
 check(trace.equals("1,2,3,4,5,6,7,8,9,10,F"+(mode==13?3:8)+","),trace);
 check(report.contains(persist?"성공 9 · 건너뜀 0 · 실패 1":"성공 10 · 건너뜀 0 · 실패 0"),report);
 check(report.contains("화면 복귀 미확인")== (mode==12),report);
 check(report.contains(persist?"불일치칸=[1, 2, 3]":"마지막 조회 확인"),report);
 for(HeatTest h:beds.values())check(h.commits==1 && h.presses==(mode==13?13:31),"extra write");
 System.out.println("269 "+trace+" persistent="+persist);
}
public static void main(String[] args){
 for(String f:List.of("normal","missing","conflict","loading","mixed"))new MacroService().twice(f);
 HeatTest h=new HeatTest();h.fault="during";
 check(h.setHeat(null,13).k==-1 && h.commits==0 && h.presses==1,"continued after row lost: "+h.presses);
 HeatTest stale=new HeatTest();stale.v=new int[]{50,50,50,50};stale.fault="stale";
 check(stale.setHeat(null,13).k==-1 && stale.presses==0 && stale.commits==0,"stale skip");
 HeatTest malformed=new HeatTest();malformed.v=new int[]{44,44,44,44};malformed.fault="malformed";
 check(malformed.setHeat(null,13).k==-1 && malformed.presses==0 && malformed.commits==0,"duplicate slash");
 new MacroService().video();
 new MacroService().field269(13,false);
 new MacroService().field269(12,false);
 new MacroService().field269(12,true);
 new MacroService().cycles("",false);
 new MacroService().cycles("",true);
 new MacroService().cycles("delay",false);
 new MacroService().cycles("delay",true);
 new MacroService().field267("field267");
 new MacroService().field267("reopen");
 for(String route:List.of("thumb","outer","rejected","unchanged","partial","unknown","switch","falseChanged","lostControl","lateSlider","lateReject","moving"))
  new MacroService().sliderMatrix(route);
 System.out.println(checks+" replay checks passed");
}
}
""" + heat.java[heat.java.index("class HeatTest"):].replace("private Result setHeat(", "Result setHeat(").replace("private Result finalHeatCheck(", "Result finalHeatCheck(")
with tempfile.TemporaryDirectory() as d:
    path=Path(d)/"MacroService.java"
    path.write_text(s)
    subprocess.run(["java",str(path)],check=True,timeout=40)
