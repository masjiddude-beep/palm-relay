package com.palmrelay.mobile;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class GesturePathPolicyTest {
    private static final GesturePathPolicy.Box ROOT = box(0,0,1000,2000);
    private static GesturePathPolicy.Box box(int l,int t,int r,int b){
        return new GesturePathPolicy.Box(l,t,r,b);
    }
    private static GesturePathPolicy.Window window(int id,int layer,boolean target,GesturePathPolicy.Box... r){
        return new GesturePathPolicy.Window(id,layer,target,Arrays.asList(r));
    }
    private static void expect(GesturePathPolicy.Decision expected,List<GesturePathPolicy.Window> windows,
                               double x,double y,double x2,double y2){
        GesturePathPolicy.Decision result=GesturePathPolicy.check(7,ROOT,windows,x,y,x2,y2);
        if(result!=expected)throw new AssertionError("Expected "+expected+" but got "+result);
    }
    public static void main(String[] args){
        GesturePathPolicy.Window app=window(7,10,true,box(0,80,1000,1900));
        GesturePathPolicy.Window behind=window(2,2,false,ROOT);
        GesturePathPolicy.Window keyboard=window(3,12,false,box(0,1500,1000,2000));
        GesturePathPolicy.Window overlay=window(4,12,false,box(0,80,1000,200));
        // Normal Chrome swipe and tap remain allowed even if another window is behind Chrome.
        expect(GesturePathPolicy.Decision.ALLOWED,Arrays.asList(app,behind),500,1400,500,500);
        expect(GesturePathPolicy.Decision.ALLOWED,Arrays.asList(app,behind),500,800,500,800);
        // A visible keyboard or overlay along the actual path is never ignored.
        expect(GesturePathPolicy.Decision.BLOCKED,Arrays.asList(app,keyboard),500,1700,500,500);
        expect(GesturePathPolicy.Decision.ALLOWED,Arrays.asList(app,keyboard),500,1400,500,500);
        expect(GesturePathPolicy.Decision.BLOCKED,Arrays.asList(app,overlay),500,800,500,150);
        expect(GesturePathPolicy.Decision.BLOCKED,Arrays.asList(app,window(8,10,false,box(0,900,1000,1000))),500,1200,500,500);
        // A diagonal's bounding rectangle is not its actual path.
        expect(GesturePathPolicy.Decision.ALLOWED,Arrays.asList(app,window(9,12,false,box(100,1000,200,1100))),100,400,900,1400);
        expect(GesturePathPolicy.Decision.BLOCKED,Arrays.asList(app,window(9,12,false,box(480,880,520,920))),100,400,900,1400);
        // Require continuous path coverage, including holes and split-window boundaries.
        GesturePathPolicy.Window split=window(7,10,true,box(0,80,1000,900),box(0,1100,1000,1900));
        expect(GesturePathPolicy.Decision.OUTSIDE_TARGET,Arrays.asList(split,behind),500,1500,500,500);
        GesturePathPolicy.Window adjacent=window(7,10,true,box(0,80,1000,900),box(0,900,1000,1900));
        expect(GesturePathPolicy.Decision.ALLOWED,Collections.singletonList(adjacent),500,1600,500,500);
        expect(GesturePathPolicy.Decision.OUTSIDE_TARGET,Collections.singletonList(app),500,1950,500,500);
        expect(GesturePathPolicy.Decision.OUTSIDE_TARGET,Collections.singletonList(app),1000,800,1000,500);
        expect(GesturePathPolicy.Decision.TARGET_UNAVAILABLE,Collections.singletonList(behind),500,1200,500,500);
        expect(GesturePathPolicy.Decision.TARGET_UNAVAILABLE,Arrays.asList(app,app),500,1200,500,500);
        expect(GesturePathPolicy.Decision.TARGET_UNAVAILABLE,Collections.singletonList(window(7,10,false,ROOT)),500,1200,500,500);
        expect(GesturePathPolicy.Decision.TARGET_UNAVAILABLE,Collections.singletonList(window(7,10,true)),500,1200,500,500);
        System.out.println("PASS: 16 gesture path, occlusion, region and window identity cases");
    }
}
