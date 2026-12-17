<?php
// Посредник сайта (docs/WEB-HOST.md): вход в аккаунт, онлайн и список модов берёт у игрового сервера сам — игроки его адреса не видят.
// Настройки — private/conf.php: <?php return ['url' => 'https://…', 'secret' => '…', 'pin' => 'sha256//…', 'host' => '…', 'hosts' => […], 'http_ok' => false];
// За пределы public_html хостинг сайту выйти не даёт, поэтому они внутри: PHP их выполняет, а не показывает, и .htaccess папку закрывает.
$conf = @include __DIR__ . '/private/conf.php';
$cache = __DIR__ . '/private/cache';
$op = (string)($_GET['op'] ?? '');

function answer(int $code, string $body, string $type = 'application/json; charset=utf-8'): never {
    http_response_code($code);
    header('Content-Type: ' . $type);
    header('Cache-Control: no-store');
    header('Content-Length: ' . strlen($body));
    echo $body;
    exit;
}

function fail(int $code, string $why): never {
    answer($code, json_encode(['ok' => false, 'error' => $why]));
}

/** Запрос к игровому серверу: [код, тело]; код 0 — не ответил. */
function ask(string $path, ?string $post = null, int $wait = 8) {
    global $conf;
    $c = curl_init($conf['url'] . $path);
    curl_setopt_array($c, [
        CURLOPT_RETURNTRANSFER => true, CURLOPT_CONNECTTIMEOUT => 4, CURLOPT_TIMEOUT => $wait, CURLOPT_FOLLOWLOCATION => false,
        CURLOPT_PROTOCOLS => CURLPROTO_HTTPS,
        // сертификат там свой, без имени сервера: верим только ключу из настроек
        CURLOPT_SSL_VERIFYPEER => false, CURLOPT_SSL_VERIFYHOST => 0, CURLOPT_PINNEDPUBLICKEY => $conf['pin'],
        CURLOPT_HTTPHEADER => ['X-Relay: ' . $conf['secret'], 'X-Player: ' . $_SERVER['REMOTE_ADDR'], 'Content-Type: application/json', 'Expect:'],
    ]);
    if ($post !== null) curl_setopt($c, CURLOPT_POSTFIELDS, $post);
    $b = curl_exec($c);
    return [$b === false ? 0 : curl_getinfo($c, CURLINFO_RESPONSE_CODE), (string)$b];
}

function put(string $f, string $b): void {
    @mkdir(dirname($f), 0700, true);
    $t = $f . '.' . bin2hex(random_bytes(4));
    if (file_put_contents($t, $b) === strlen($b)) rename($t, $f);
    else @unlink($t);
}

/** Ответ, который меняется редко: свежий — из кэша, сервер молчит — прошлый. */
function cached(string $name, string $path, int $ttl, callable $ok): string {
    global $cache;
    $f = "$cache/$name";
    if (is_file($f) && time() - filemtime($f) < $ttl) return (string)file_get_contents($f);
    if (is_file($f)) @touch($f); // остальные, кто пришёл в эту же секунду, получат прошлый
    [$code, $b] = ask($path, null, 5);
    if ($code === 200 && $ok($b)) {
        put($f, $b);
        @touch("$f.ok"); // когда сервер ответил сам, а не из кэша
        return $b;
    }
    return is_file($f) ? (string)file_get_contents($f) : '';
}

if (!is_array($conf)) fail(503, 'setup');

if ($op === 'status') {
    $b = cached('status', '/account/status', 3, fn($b) => is_array(json_decode($b, true)));
    $b === '' ? fail(502, 'server') : answer(200, $b);
}

if ($op === 'online') { // для страницы сайта: только названия и онлайн, без адресов игры; live = сервер отвечал в последние две минуты
    $d = json_decode(cached('status', '/account/status', 3, fn($b) => is_array(json_decode($b, true))), true);
    $live = is_array($d) && is_file("$cache/status.ok") && time() - filemtime("$cache/status.ok") < 120;
    $modes = array_map(fn($m) => ['id' => $m['id'] ?? '', 'name' => $m['name'] ?? '', 'online' => $live ? ($m['online'] ?? null) : null], $d['modes'] ?? []);
    answer(200, json_encode(['ok' => true, 'live' => $live, 'modes' => $modes], JSON_UNESCAPED_UNICODE));
}

if ($op === 'mods') {
    $b = cached('mods', '/modes/paper.txt', 30, fn($b) => str_starts_with($b, 'honoka-mods 1'));
    if ($b === '') fail(502, 'server');
    $h = (string)($_SERVER['HTTP_HOST'] ?? '');
    $here = 'https://' . (in_array($h, $conf['hosts'] ?? [], true) ? $h : $conf['host']) . '/upd/files/mods26/';
    answer(200, preg_replace('~https://[^ /]+/cadance/upd/files/mods26/~', $here, $b), 'text/plain; charset=utf-8');
}

if ($op === 'mod') { // наш мод 26.3, которого тут ещё нет: взять с сервера один раз, дальше отдаёт сам хостинг
    $sha = (string)($_GET['sha'] ?? '');
    if (!preg_match('/^[0-9a-f]{64}$/', $sha)) fail(404, 'path');
    if (strpos(cached('mods', '/modes/paper.txt', 30, fn($b) => str_starts_with($b, 'honoka-mods 1')), "\n$sha ") === false) fail(404, 'path');
    [$code, $b] = ask('/mods26/' . $sha, null, 60);
    if ($code !== 200 || hash('sha256', $b) !== $sha) fail(502, 'server');
    put(__DIR__ . '/upd/files/mods26/' . $sha, $b);
    answer(200, $b, 'application/octet-stream');
}

if (in_array($op, ['check', 'login', 'register', 'change'], true)) {
    if ($_SERVER['REQUEST_METHOD'] !== 'POST') fail(405, 'method');
    $https = ($_SERVER['HTTPS'] ?? '') === 'on' || ($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '') === 'https' || ($_SERVER['HTTP_HTTPS'] ?? '') === 'on';
    if (!$https && empty($conf['http_ok'])) fail(403, 'https');
    $in = (string)file_get_contents('php://input', false, null, 0, 4097);
    if (strlen($in) > 4096) fail(413, 'size');
    [$code, $b] = ask('/account/' . $op, $in, 12);
    $code === 0 || $code >= 500 ? fail(502, 'server') : answer($code, $b);
}
fail(404, 'path');
