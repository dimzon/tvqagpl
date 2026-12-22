# InjectorDaemon запускается через app_process по строке CLASSPATH
# (MouseInjector.start) — Java-ссылки на класс нет, R8 его вырезает.
-keep class io.github.dimzon.tvqagpl.InjectorDaemon {
    public static void main(java.lang.String[]);
}
