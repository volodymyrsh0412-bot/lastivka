package androidx.test.runner.intent;
public final class IntentStubberRegistry {
  private static volatile IntentStubber instance;
  public static IntentStubber getInstance() { return instance; }
  public static boolean isLoaded() { return instance != null; }
  public static void load(IntentStubber s) { instance = s; }
}
