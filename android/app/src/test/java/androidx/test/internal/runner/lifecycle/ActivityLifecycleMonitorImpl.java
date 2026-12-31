package androidx.test.internal.runner.lifecycle;
import androidx.test.runner.lifecycle.*;
import android.app.Activity;
import java.util.*;
public final class ActivityLifecycleMonitorImpl implements ActivityLifecycleMonitor {
  private final List<ActivityLifecycleCallback> callbacks = new ArrayList<>();
  private final Map<Activity, Stage> stages = new IdentityHashMap<>();
  public ActivityLifecycleMonitorImpl() {}
  public synchronized void addLifecycleCallback(ActivityLifecycleCallback c) { callbacks.add(c); }
  public synchronized void removeLifecycleCallback(ActivityLifecycleCallback c) { callbacks.remove(c); }
  public synchronized Stage getLifecycleStageOf(Activity a) { return stages.get(a); }
  public synchronized Collection<Activity> getActivitiesInStage(Stage s) {
    List<Activity> out = new ArrayList<>();
    for (Map.Entry<Activity, Stage> e : stages.entrySet()) if (e.getValue() == s) out.add(e.getKey());
    return out;
  }
  public void signalLifecycleChange(Stage s, Activity a) {
    List<ActivityLifecycleCallback> copy;
    synchronized (this) { if (s == Stage.DESTROYED) stages.remove(a); else stages.put(a, s); copy = new ArrayList<>(callbacks); }
    for (ActivityLifecycleCallback c : copy) c.onActivityLifecycleChanged(a, s);
  }
}
