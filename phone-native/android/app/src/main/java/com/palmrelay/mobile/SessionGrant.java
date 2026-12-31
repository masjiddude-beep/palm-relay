package com.palmrelay.mobile;

/** A locally accepted grant; not transferred to the server or across app restarts. */
final class SessionGrant {
    private final String owner, target;
    private final long generation, expires;
    SessionGrant(String owner,String target,long generation,long expires){
        if(owner==null||target==null||owner.isEmpty()||target.isEmpty())throw new IllegalArgumentException();
        this.owner=owner;this.target=target;this.generation=generation;this.expires=expires;
    }
    boolean allows(String requestOwner,String requestTarget,long currentGeneration,long now){
        return owner.equals(requestOwner)&&target.equals(requestTarget)&&generation==currentGeneration&&now<expires;
    }
}
