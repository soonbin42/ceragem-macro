"""Replay two complete runs using production queue, target selection and heat controller."""
import batch_test as queue
import heat_test as heat
import tempfile, subprocess
from pathlib import Path
s=queue.code.replace('int speed=1,selSpine,selAbd;', '''int speed=1,count=10;
 Set<Integer> selSpine=Set.of(6,7,8),selAbd=Set.of(8,9,10);
 boolean modified(int d){return false;}''')
s=s.replace('List<Integer> devicesFor(Config c,int m){return List.of(1,2,3);}',queue.part("private List<Integer> devicesFor","private static String modeTitle"))
s=s[:s.index('Result doDevice(')]+"""
Map<Integer,HeatTest> beds=new TreeMap<>();
Result doDevice(Config c,int mode,String name,boolean rel,int d){
 trace+=d+",";
 HeatTest bed=beds.get(d);
 if(mode!=13 || bed==null)throw new AssertionError("wrong target "+d);
 HeatTest.Result result=bed.setHeat(null,mode);
 return result.k==1?Result.ok("saved"):result.k==0?Result.skip("same"):Result.fail("read").noRetry();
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
public static void main(String[] args){
 for(String f:List.of("normal","missing","conflict","loading","mixed"))new MacroService().twice(f);
 HeatTest h=new HeatTest();h.fault="during";
 check(h.setHeat(null,13).k==-1 && h.commits==0 && h.presses==1,"continued after row lost: "+h.presses);
 HeatTest stale=new HeatTest();stale.v=new int[]{50,50,50,50};stale.fault="stale";
 check(stale.setHeat(null,13).k==-1 && stale.presses==0 && stale.commits==0,"stale skip");
 HeatTest malformed=new HeatTest();malformed.v=new int[]{44,44,44,44};malformed.fault="malformed";
 check(malformed.setHeat(null,13).k==-1 && malformed.presses==0 && malformed.commits==0,"duplicate slash");
 System.out.println(checks+" replay checks passed");
}
}
""" + heat.java[heat.java.index("class HeatTest"):].replace("private Result setHeat(", "Result setHeat(")
with tempfile.TemporaryDirectory() as d:
    path=Path(d)/"MacroService.java"
    path.write_text(s)
    subprocess.run(["java",str(path)],check=True,timeout=40)
