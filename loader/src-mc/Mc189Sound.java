/**
 * Звук блока свежей версии (docs: README «Звуки блоков 26.3»): события mc189s:block.<группа>.break/step/place из
 * пака Mc189ModernPack вместо ванильных «dig./step.» по материалу. SoundType 1.8.9 = afh$b: a() ломание, c() шаги,
 * b() установка (её проигрывает сервер пакетом 0x29 — тем же именем).
 */
public class Mc189Sound extends afh.b {
    final String g;

    public Mc189Sound(String group) {
        super(group, 1.0F, 1.0F);
        this.g = group;
    }

    public String a() {
        return "mc189s:block." + g + ".break";
    }

    public String c() {
        return "mc189s:block." + g + ".step";
    }

    public String b() {
        return "mc189s:block." + g + ".place";
    }
}
