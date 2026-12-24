/* Ядро Cadance26 (Rust, port26/launcher26/src/capi.rs) — C API для приложения Mac. ABI 1: менять вместе с capi.rs,
 * только дописывать. Строки на входе — UTF-8 с нулём (NULL = пустая). char* на выходе — JSON, освобождать cad_free.
 * Callback зовётся из ФОНОВОГО потока; строка действует только на время вызова. Долгие вызовы (login, register,
 * change_pass, report, update, news) блокируют — звать не из главного потока. */
#ifndef CADANCE_CORE_H
#define CADANCE_CORE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* событие: {"ev":"state",...} | {"ev":"log","line":...} | {"ev":"notice","text":...,"update":{...}} */
typedef void (*cad_callback)(void *user, const char *json);

/* чисел на грань в cad_hero_scene: x,y ×4; u,v ×4; свет; плащ */
#define CAD_QUAD_FLOATS 18

void cad_free(char *s);
void cad_free_bytes(uint8_t *p, size_t len);

char *cad_version(void);
char *cad_init(const char *root, const char *resources, cad_callback cb, void *user);
char *cad_state(void);
char *cad_log(uint32_t n);

char *cad_accounts(void);
int32_t cad_has_key(const char *nick);
char *cad_login(const char *nick, const char *pass);
char *cad_register(const char *nick, const char *pass, const char *repeat);
char *cad_change_pass(const char *old_pass, const char *pass, const char *repeat);
char *cad_forget(const char *nick);
char *cad_logout(void);

char *cad_settings_get(void);
char *cad_settings_set(const char *patch_json);
char *cad_modes(void);
char *cad_skin_set(const char *png_path, int32_t cape);
char *cad_skin_clear(int32_t cape);
char *cad_skin_slim(int32_t on);
char *cad_open_game_dir(void);

char *cad_hero_info(void);
uint8_t *cad_hero_texture(int32_t which, uint32_t *w, uint32_t *h, size_t *len);
size_t cad_hero_scene(int32_t mode, int32_t slim, int32_t cape, float t, float look_x, float look_y,
                      float x, float y, float w, float h, float *out, size_t cap);
void cad_hero_look(float px, float py, float x, float y, float w, float h, float *out);

char *cad_play(const char *args_json);
char *cad_cancel(void);
char *cad_boot(void);
char *cad_repair(void);
char *cad_report(void);
char *cad_trouble_close(void);
char *cad_update(void);

/* Самообновление приложения (launcher26/src/macupd.rs, README «Самообновление»).
 * cad_mac_state — без сети: {"ok","build","staged":{build,url,sha256,size}|null,"last":{"ok","build","why"}|null}
 *   (last — итог прошлой замены, отдаётся один раз);
 * cad_mac_check — сеть: ответ cad_update + "staged","last";
 * cad_mac_download — сеть, блокирует: скачать новый .dmg (sha256 и размер из подписанного списка), ход — cb из того же
 *   потока (не чаще ~1%); {"ok","build","dmg","size"};
 * cad_mac_apply — запустить помощника замены (app_path = Bundle.main.bundlePath); ok — окну сразу выйти. */
typedef void (*cad_progress)(void *user, uint64_t done, uint64_t total);
char *cad_mac_state(void);
char *cad_mac_check(void);
char *cad_mac_download(cad_progress cb, void *user);
char *cad_mac_apply(const char *app_path);

/* новости с сайта (блокирует; без сети — сохранённая копия): {"ok","items":[{title,date?,when?,text?,image?}],"source"} */
char *cad_news(void);

#ifdef __cplusplus
}
#endif

#endif
