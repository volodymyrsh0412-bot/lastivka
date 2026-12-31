package androidx.test.platform.app;
public final class InstrumentationRegistry {
  private static volatile android.app.Instrumentation inst;
  private static volatile android.os.Bundle args = new android.os.Bundle();
  public static android.app.Instrumentation getInstrumentation() { return inst; }
  public static android.os.Bundle getArguments() { return args; }
  public static void registerInstance(android.app.Instrumentation i, android.os.Bundle b) { inst = i; args = b; }
}
