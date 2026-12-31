package com.palmrelay.mobile;

public final class SessionGrantTest {
    private static void check(boolean condition){if(!condition)throw new AssertionError();}
    public static void main(String[] args){
        SessionGrant g=new SessionGrant("plugin-a","com.example.app",7,300000);
        check(g.allows("plugin-a","com.example.app",7,299999));
        check(!g.allows("plugin-b","com.example.app",7,1000));
        check(!g.allows("plugin-a","com.other.app",7,1000));
        check(!g.allows("plugin-a","com.example.app",8,1000));
        check(!g.allows("plugin-a","com.example.app",7,300000));
        check(!g.allows(null,"com.example.app",7,1000));
        SessionGrant phone=new SessionGrant("plugin-a","*",7,300000);
        check(phone.phoneWide());check(!g.phoneWide());
        check(phone.allows("plugin-a","com.example.app",7,1));
        check(phone.allows("plugin-a","com.other.app",7,1));
        check(!phone.allows("plugin-b","com.example.app",7,1));
        check(!phone.allows("plugin-a","com.example.app",8,1));
        check(!phone.allows("plugin-a","com.example.app",7,300000));
        check(!phone.allows("plugin-a",null,7,1));
        System.out.println("PASS: grant owner, target, transport epoch and expiration");
    }
}
