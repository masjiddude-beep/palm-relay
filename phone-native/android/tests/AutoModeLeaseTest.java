package com.palmrelay.mobile;
public final class AutoModeLeaseTest {
    private static void check(boolean x){if(!x)throw new AssertionError();}
    public static void main(String[] a){
        AutoModeLease l=new AutoModeLease();
        check(!l.active(100,1,true));
        check(!l.arm(100,1,false));check(!l.active(100,1,true));
        check(l.arm(100,1,true));check(!l.consume(101,1,true,false));
        check(!l.consume(101,2,true,true));check(!l.consume(101,1,false,true));
        check(l.active(101,1,true));check(l.consume(102,1,true,true));
        check(!l.consume(103,1,true,true)); // no second task
        check(l.arm(200,2,true));check(!l.active(200+AutoModeLease.WINDOW_MS,2,true));
        check(!l.consume(200+AutoModeLease.WINDOW_MS,2,true,true));
        check(l.arm(300,3,true));l.clear();check(!l.active(301,3,true));
        check(TapPolicy.classify("Download",null)==TapPolicy.ROUTINE);
        check(TapPolicy.classify("Download anyway",null)==TapPolicy.REVIEW);
        check(TapPolicy.classify("Install",null)==TapPolicy.REVIEW);
        System.out.println("PASS: local, unlocked, generation-bound, single-task Auto Mode");
    }
}
