import com.jinanhealing.ceragemmacro.*;
import java.util.*;
class StateTest {
 public static void main(String[] args) throws Exception {
  var parse=Config.class.getDeclaredMethod("parseSet",String.class,int.class);
  parse.setAccessible(true);
  if(!parse.invoke(null,"-1,0,1,2,2,x,3,99",2).equals(Set.of(1,2)))throw new AssertionError();
  int checks=1;
  for(int count=1;count<=30;count++) for(int mask=0;mask<4;mask++){
   Config c=new Config();c.count=count;
   if((mask&1)!=0)c.selSpine.add(count);
   if((mask&2)!=0)c.selAbd.add(count);
   if(!c.selectedList().equals(mask==0?List.of():List.of(count)))throw new AssertionError();
   if(c.pagesFor(count).size()!=Integer.bitCount(mask))throw new AssertionError();
   for(int state=0;state<4;state++){
    c.status.put(count,1+2*state);
    if(c.modified(count)!=(state!=mask))throw new AssertionError();
    checks++;
   }
  }
  System.out.println(checks+" state checks passed");
 }
}
