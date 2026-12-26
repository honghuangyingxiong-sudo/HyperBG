import com.ciallo.hyperbackground.render.RenderCore;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

public class RenderCheck {
    // Frozen v174 constants and scale operations, independent from both v175 implementations.
    private static float[] reference(float[] v, boolean highlight) {
        float[] t = {0,2,.5f,.8f,.15f,2.4f,.3f,.2f,0,0,0,.06f,.06f,.06f,.6f,.15f,.4f,
            1.36f,1,72,3.8f,80,1000,1.2f,.6f,-.4f,.6f,-.8f,1.8f,1.2f,1,1.1764706f,3,0,0,0,0,0,0,0,0,0};
        int[] channels={4,5,6,7,21,24,28,32,33,34,35};
        for (int j=0;j<channels.length;j++){
            int k=channels[j];
            if(k==5) t[k]=Math.max(.5f,Math.min(1.5f,1f+v[j]/100f));
            else t[k]=t[k]==0f?v[j]:t[k]*(1f+v[j]/100f);
        }
        if(!highlight)t[24]=t[28]=0;
        Arrays.fill(t,11,17,0f);
        return t;
    }
    private static final String[] hints=("icon badge avatar button switch checkbox radio divider indicator progress seekbar loading tab chip dot thumb cursor handle scrim mask ripple toast tooltip snackbar bubble arrow shadow").split(" ");
    private static int expected(String name){
        String s=name.toLowerCase(Locale.ROOT);
        int mask=0;
        for(String hint:hints) if(s.contains(hint))mask|=hint.equals("badge")?1:3;
        if(s.contains("cardview")||s.contains("roundrectdrawable")||s.contains("smoothframelayout"))mask|=4;
        if(s.contains("roundrect"))mask|=8;
        return mask;
    }
    public static void main(String[] args){
        if(RenderCore.isReady()||RenderCore.nameFlags("Icon")!=-1||RenderCore.glass(new float[11],true)!=null)
            throw new AssertionError("unexpected early load");
        boolean ok=RenderCore.prepare();
        if(args[0].equals("absent")){
            if(ok||RenderCore.nameFlags("Icon")!=-1||RenderCore.glass(new float[11],true)!=null)
                throw new AssertionError("unavailable library fallback");
            System.out.println("missing library fallback OK");
            return;
        }
        if(!ok) throw new AssertionError("render library not loaded");
        if(args[0].equals("file")){
            if(!RenderCore.copy(0,1,Long.parseLong(args[1])))throw new AssertionError("short copy");
            return;
        }
        if(RenderCore.nameFlags("卡片")!=-1||RenderCore.nameFlags("a".repeat(257))!=-1||
           RenderCore.glass(new float[10],true)!=null||RenderCore.copy(-1,-1,123))
            throw new AssertionError("bad input");
        String[] suffix={"RoundRectDrawable","CardView","smoothFrameLayout","RoundRect","Badge","Row"};
        Random rnd=new Random(175);
        for(int i=0;i<20000;i++){
            float[] cfg=new float[11];
            for(int j=0;j<11;j++)cfg[j]=i==0?-0f:i==1?50f:i==2?-50f:(float)(rnd.nextDouble()*100-50);
            boolean highlight=(i&1)==0;
            float[] a=reference(cfg,highlight), b=RenderCore.glass(cfg,highlight);
            if (b==null||b.length!=42)throw new AssertionError("shape");
            for (int k=0;k<42;k++)
                if(Float.floatToRawIntBits(a[k])!=Float.floatToRawIntBits(b[k]))throw new AssertionError("channel "+k);
            String name="View"+i+(i%3==0?"":hints[i%hints.length].toUpperCase(Locale.ROOT))+suffix[rnd.nextInt(suffix.length)];
            if (RenderCore.nameFlags(name)!=expected(name))throw new AssertionError("hint "+name);
        }
        System.out.println("ART 840000/840000 float channels identical to v174; 20000 name flags match");
    }
}
