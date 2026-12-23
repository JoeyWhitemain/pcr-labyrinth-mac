import java.util.Arrays;

// Region averages from the assistant's retained 352x198 JPEG preview, not a native screenshot.
class CouponCheck {
    static void require(boolean condition){if(!condition)throw new AssertionError();}
    static void patch(int[] data,int x,int y,int w,int h,int l,int cb,int cr){
        double r=l+1.402*(cr-128), b=l+1.772*(cb-128), g=l-.344*(cb-128)-.714*(cr-128);
        int color=0xff000000|(int)Math.min(255,r)<<16|(int)Math.min(255,g)<<8|(int)Math.min(255,b);
        for(int j=(y*1080+99)/198;j<((y+h)*1080+99)/198;j++)
            Arrays.fill(data,j*1920+(x*1920+176)/352,j*1920+((x+w)*1920+176)/352,color);
    }
    static void test(){
        int[] p=new int[1920*1080];
        patch(p,127,82,8,34,39,135,125);
        patch(p,217,82,8,34,59,134,121);
        patch(p,145,142,62,6,67,129,139);
        patch(p,141,62,43,11,208,121,108);
        patch(p,145,125,62,9,152,119,87);
        int[][] evidence={{222,109,141,238,121,131},{219,107,141,237,121,131},{219,107,141,236,121,130},
            {220,104,142,242,121,131},{219,104,142,240,121,131},{220,105,141,240,121,131}};
        int i=0;
        for(int y:new int[]{76,99})for(int x:new int[]{143,167,190}){
            require(!ChannelCoupon.matches(p,.3,.3));
            var c=evidence[i++];
            patch(p,x,y,18,8,c[0],c[1],c[2]);
            patch(p,x,y+8,18,11,c[3],c[4],c[5]);
        }
        require(ChannelCoupon.matches(p,.29,.31));
        require(!ChannelCoupon.matches(p,.19,.31)&&!ChannelCoupon.matches(p,.31,0));
        patch(p,145,125,62,9,140,145,164);
        require(!ChannelCoupon.matches(p,.3,.3));
        var g=new ChannelCoupon();
        Object a=new Object(), b=new Object();
        g.observe(a,true,100);g.observe(a,true,500);g.observe(a,true,500);
        require(!g.take(a,800));
        g.observe(a,false,600);g.observe(a,true,900);
        require(!g.take(a,1000));
        g.observe(a,true,1300);g.observe(a,true,1700);
        require(!g.take(b,1800)&&g.take(a,1800)&&!g.take(a,1810));
        g.observe(a,true,2000);require(!g.take(a,2000));
        g.observe(b,true,2100);g.observe(b,true,2500);g.observe(b,true,2900);
        require(!g.take(b,4100));
        System.out.println("Offline coupon preview samples, title gate, expiry and one-shot return passed");
    }
}
