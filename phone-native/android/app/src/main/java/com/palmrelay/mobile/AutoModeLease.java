package com.palmrelay.mobile;

/** In-memory opt-in for the next explicitly requested assistance task only. */
final class AutoModeLease {
    static final long WINDOW_MS=300000L;
    private long generation=-1,expires;
    boolean arm(long now,long currentGeneration,boolean idleAndUnlocked){
        if(!idleAndUnlocked)return false;
        generation=currentGeneration;expires=now+WINDOW_MS;return true;
    }
    boolean active(long now,long currentGeneration,boolean unlocked){
        return unlocked&&generation==currentGeneration&&now<expires;
    }
    boolean consume(long now,long currentGeneration,boolean unlocked,boolean validInvitation){
        if(!validInvitation||!active(now,currentGeneration,unlocked))return false;
        clear();return true;
    }
    long expires(){return expires;}
    void clear(){generation=-1;expires=0;}
}
