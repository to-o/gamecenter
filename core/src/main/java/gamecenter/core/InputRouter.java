package gamecenter.core;

import java.util.*;

/**
 * Single-queue descriptor transactions. Backend reads must be complete and fresh.
 * Exclusive routing ownership is a deployment prerequisite: Android has no CAS or owner token.
 */
public final class InputRouter {
    public record Device(String descriptor, CorePolicy.Input route, String readerDescriptorTarget) {
        public Device {
            if (descriptor == null || descriptor.isBlank()) throw new IllegalArgumentException("descriptor");
            Objects.requireNonNull(route);
        }
    }
    public record View(boolean known, SystemObservation.Hdmi target,
                       List<Device> devices, Map<String,String> associations) {
        public View { devices=List.copyOf(devices); associations=Map.copyOf(associations); }
    }
    public interface Backend {
        View read() throws Exception;
        void add(String descriptor, String target) throws Exception;
        void remove(String descriptor) throws Exception;
    }
    public enum Result { CHANGED, NO_CHANGE, CONFLICT, UNKNOWN, NOT_VERIFIED }
    /** Durable intent record; never grants permission to remove a prior process's mapping. */
    public record Entry(String target, boolean verified) {}
    public interface Journal {
        Map<String,Entry> read() throws Exception;
        void put(String descriptor, Entry entry) throws Exception;
        void remove(String descriptor) throws Exception;
    }
    private static final class MemoryJournal implements Journal {
        private final Map<String,Entry> data=new HashMap<>();
        public Map<String,Entry> read(){return Map.copyOf(data);}
        public void put(String descriptor,Entry entry){data.put(descriptor,entry);}
        public void remove(String descriptor){data.remove(descriptor);}
    }
    private final Backend backend;
    private final Journal journal;
    // Deliberately process-local. Never adopt pre-existing or ambiguous mappings.
    private final Map<String,String> owned=new HashMap<>();
    public InputRouter(Backend backend) { this(backend,new MemoryJournal()); }
    public InputRouter(Backend backend,Journal journal) {
        this.backend=Objects.requireNonNull(backend); this.journal=Objects.requireNonNull(journal);
    }
    public int unresolvedCount() throws Exception {
        int count=0;
        for(var e:journal.read().entrySet())
            if(!e.getValue().verified()||!e.getValue().target().equals(owned.get(e.getKey())))count++;
        return count;
    }
    public int ownedCount() { return owned.size(); }
    /** Snapshot only; callers must not infer system ownership from this map alone. */
    public Map<String,String> ownedSnapshot() { return Map.copyOf(owned); }

    /** Observation may skip an unnecessary cleanup read, but never authorizes a write. */
    public boolean canSkipStaleCleanup(View v){
        if(owned.isEmpty())return true;
        if(v==null||!v.known()||v.target()==null)return false;
        for(var e:owned.entrySet()){
            if(!e.getValue().equals(v.target().uniqueId())||!e.getValue().equals(v.associations().get(e.getKey())))return false;
            long matching=v.devices().stream().filter(d->d.descriptor().equals(e.getKey())
                &&d.route()==CorePolicy.Input.VERIFIED&&e.getValue().equals(d.readerDescriptorTarget())).count();
            if(matching!=1)return false;
        }
        return true;
    }

    /** Bind at most one unbound descriptor. Retry/reconcile is owned by CoreService. */
    public Result bindOne(SystemObservation.Hdmi expected) throws Exception {
        Objects.requireNonNull(expected);
        View v=backend.read();
        if (!v.known()||!expected.equals(v.target())) return Result.UNKNOWN;
        // Previous-process or unverified intent requires manual recovery. Never adopt it.
        if(unresolvedCount()!=0)return Result.UNKNOWN;
        Set<String> seen=new HashSet<>();
        for (Device d:v.devices()) {
            if(!seen.add(d.descriptor())||d.route()==CorePolicy.Input.UNKNOWN) return Result.UNKNOWN;
            String existing=v.associations().get(d.descriptor());
            if(d.route()==CorePolicy.Input.CONFLICT ||
                (existing!=null&&!expected.uniqueId().equals(existing))) return Result.CONFLICT;
            if(d.route()==CorePolicy.Input.VERIFIED && !expected.uniqueId().equals(existing))
                return Result.UNKNOWN;
            if(d.route()==CorePolicy.Input.NEEDS_BIND && existing!=null) return Result.UNKNOWN;
            if(d.route()!=CorePolicy.Input.NEEDS_BIND&&d.route()!=CorePolicy.Input.VERIFIED)
                return Result.UNKNOWN;
        }
        for(Device d:v.devices()) {
            if(d.route()!=CorePolicy.Input.NEEDS_BIND) continue;
            // Re-read immediately before mutation; no unconditional removal/overwrite.
            View check=backend.read();
            if(!v.equals(check))return Result.UNKNOWN;
            if(owned.size()>=16)return Result.UNKNOWN;
            journal.put(d.descriptor(),new Entry(expected.uniqueId(),false));
            backend.add(d.descriptor(),expected.uniqueId());
            View after=backend.read();
            if(!after.known()||!expected.equals(after.target())
                ||!expected.uniqueId().equals(after.associations().get(d.descriptor())))
                return Result.NOT_VERIFIED;
            long verified=after.devices().stream().filter(x->x.descriptor().equals(d.descriptor())
                &&x.route()==CorePolicy.Input.VERIFIED).count();
            if(verified!=1)return Result.NOT_VERIFIED;
            journal.put(d.descriptor(),new Entry(expected.uniqueId(),true));
            owned.put(d.descriptor(),expected.uniqueId());
            return Result.CHANGED;
        }
        return Result.NO_CHANGE;
    }

    /**
     * Remove only a mapping verified as created in this process and still identical.
     * May be called after unplug using Java service global association readback.
     * A crash or unverifiable add is NOT automatically adopted or cleaned up.
     */
    private static boolean readerCleared(View v,String descriptor) {
        if(!v.known())return false;
        List<Device> matches=v.devices().stream().filter(d->d.descriptor().equals(descriptor)).toList();
        return matches.isEmpty() || (matches.size()==1 && "<none>".equals(matches.get(0).readerDescriptorTarget()));
    }
    public Result releaseOne() throws Exception { return releaseOne(false); }
    public Result releaseStaleOne() throws Exception { return releaseOne(true); }
    private Result releaseOne(boolean staleOnly) throws Exception {
        if(owned.isEmpty())return Result.NO_CHANGE;
        View v=backend.read();
        if(!v.known())return Result.UNKNOWN;
        for(var e:new ArrayList<>(owned.entrySet())) {
            if(staleOnly && v.target()!=null && e.getValue().equals(v.target().uniqueId())
                && v.devices().stream().anyMatch(d -> d.descriptor().equals(e.getKey()))) continue;
            String existing=v.associations().get(e.getKey());
            if(existing==null) {
                if(!readerCleared(v,e.getKey()))return Result.NOT_VERIFIED;
                journal.remove(e.getKey()); owned.remove(e.getKey()); continue;
            }
            if(!e.getValue().equals(existing)) {
                journal.remove(e.getKey());
                owned.remove(e.getKey()); // Other writer changed it; never remove.
                return Result.CONFLICT;
            }
            View check=backend.read();
            if(!v.equals(check))return Result.UNKNOWN;
            backend.remove(e.getKey());
            View after=backend.read();
            if(!after.known()||after.associations().containsKey(e.getKey())||!readerCleared(after,e.getKey()))return Result.NOT_VERIFIED;
            journal.remove(e.getKey());
            owned.remove(e.getKey());
            return Result.CHANGED;
        }
        return Result.NO_CHANGE;
    }

    /**
     * Explicit recovery after the user stops dispatch and confirms exclusive routing access.
     * Never adopts ownership or deletes a mapping that differs from the durable intent.
     * Android provides no owner token; matching values are not proof of authorship.
     */
    public Result recoverUnresolvedOne() throws Exception {
        for(var e:journal.read().entrySet()) {
            String key=e.getKey(), target=e.getValue().target();
            if(e.getValue().verified()&&target.equals(owned.get(key)))continue;
            View v=backend.read();
            if(!v.known())return Result.UNKNOWN;
            String existing=v.associations().get(key);
            if(existing==null&&!readerCleared(v,key))return Result.NOT_VERIFIED;
            if(existing==null||!target.equals(existing)) {
                journal.remove(key);owned.remove(key);
                return Result.CHANGED; // only forget the obsolete local intent
            }
            View check=backend.read();
            if(!v.equals(check))return Result.UNKNOWN;
            backend.remove(key);
            View after=backend.read();
            if(!after.known()||after.associations().containsKey(key)||!readerCleared(after,key))return Result.NOT_VERIFIED;
            journal.remove(key);owned.remove(key);
            return Result.CHANGED;
        }
        return Result.NO_CHANGE;
    }

    /** Bounded cleanup; UNKNOWN or CONFLICT must remain visible, never pretend stop was clean. */
    public Result releaseAll(boolean staleOnly, int limit) throws Exception {
        if(limit<1 || limit>16)throw new IllegalArgumentException("cleanup limit");
        for(int i=0;i<limit;i++) {
            Result r=releaseOne(staleOnly);
            if(r!=Result.CHANGED)return r;
        }
        return owned.isEmpty()?Result.NO_CHANGE:Result.NOT_VERIFIED;
    }
}

