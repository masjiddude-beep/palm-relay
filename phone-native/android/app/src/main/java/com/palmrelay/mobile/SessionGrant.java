package com.palmrelay.mobile;

/** In-memory consent for one AI, one transport session, and one deadline. */
final class SessionGrant {
    private final String owner, target;
    private final long generation, expires;
    SessionGrant(String owner,String target,long generation,long expires){
        if(owner==null||target==null||owner.isEmpty()||target.isEmpty())throw new IllegalArgumentException();
        this.owner=owner;this.target=target;this.generation=generation;this.expires=expires;
    }
    boolean phoneWide(){return "*".equals(target);}
    boolean activeFor(String requestOwner,long currentGeneration,long now){
        return owner.equals(requestOwner)&&generation==currentGeneration&&now<expires;
    }
    boolean allows(String requestOwner,String requestTarget,long currentGeneration,long now){
        return requestTarget!=null&&!requestTarget.isEmpty()&&activeFor(requestOwner,currentGeneration,now)&&(phoneWide()||target.equals(requestTarget));
    }
}
