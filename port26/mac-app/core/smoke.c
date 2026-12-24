/* Проверка заголовка cadance_core.h на C (без окна, без сети и без связки ключей): версия, запуск ядра во временной
 * папке, состояние, настройки, режимы, грани героя, текстура. Windows (MinGW) и Mac:
 *   cc smoke.c -I. -L<папка libcadance_core.a> -lcadance_core <native-static-libs> -o smoke && ./smoke <временная папка> */
#include "cadance_core.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int events = 0;
static void on_event(void *user, const char *json) {
    (void)user;
    if (json && strstr(json, "\"ev\"")) events++;
}

static int show(const char *name, char *s, const char *must) {
    int ok = s && (!must || strstr(s, must));
    printf("%s %s: %s\n", ok ? "ok " : "BAD", name, s ? s : "(null)");
    cad_free(s);
    return ok;
}

int main(int argc, char **argv) {
    if (argc < 2) { fprintf(stderr, "smoke <временная папка>\n"); return 2; }
    int ok = 1;
    ok &= show("version", cad_version(), "\"abi\":1");
    ok &= show("до init", cad_state(), "\"ok\":false");
    ok &= show("init", cad_init(argv[1], NULL, on_event, NULL), "\"ok\":true");
    ok &= show("state", cad_state(), "\"busy\":false");
    ok &= show("settings", cad_settings_get(), "\"mem_mb\"");
    ok &= show("set", cad_settings_set("{\"mem_mb\":2000,\"mem_auto\":false}"), "\"mem_mb\":2048");
    ok &= show("modes", cad_modes(), "\"modes\"");
    ok &= show("accounts", cad_accounts(), "\"remembered\"");
    ok &= show("play без входа", cad_play("{}"), "\"ok\":false");
    ok &= show("boot", cad_boot(), "\"active\":false");
    ok &= show("mac_state", cad_mac_state(), "\"staged\":null");
    ok &= show("mac_apply без скачанного", cad_mac_apply("/Applications/Cadance26.app"), "\"ok\":false");
    float q[96 * CAD_QUAD_FLOATS];
    size_t n = cad_hero_scene(1, 0, 0, 0.5f, 0, 0, 181, 182, 208, 377, q, 96);
    printf("%s hero_scene: %zu граней, свет первой %.2f\n", n > 25 && n < 60 ? "ok " : "BAD", n, n ? q[16] : 0.f);
    ok &= n > 25 && n < 60;
    uint32_t w = 0, h = 0; size_t len = 0;
    uint8_t *px = cad_hero_texture(0, &w, &h, &len);
    printf("%s hero_texture: %ux%u, %zu байт\n", px && w == 64 && h == 64 && len == 64 * 64 * 4 ? "ok " : "BAD", w, h, len);
    ok &= px && len == 64 * 64 * 4;
    cad_free_bytes(px, len);
    printf("%s\n", ok ? "ВСЁ ХОРОШО" : "ЕСТЬ ОШИБКИ");
    return ok ? 0 : 1;
}
