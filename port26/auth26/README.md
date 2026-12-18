# Вход Honoka 26.4.1

После Login Hello и до Login Success сервер создаёт один Challenge на попытку.
Отправляет ClientboundCustomQuery с новым transaction_id, identifier honoka:auth
и 16 байтами challenge.bytes() в UnsizedByteArray без префикса длины.
Ждёт ровно один ServerboundCustomQueryAnswer с тем же transaction_id,
data = Some(32 байта). При отсутствии ответа, неверном номере, истечении
таймаута или отказе прервать вход. Не переходить на вход без проверки.
Ограничивать частоту попыток по адресу и имени до чтения файла.

Пример для обработчика входа с auth26 как зависимостью по пути ../auth26

~~~rust
let challenge = auth26::Challenge::new()?;
let nonce = *challenge.bytes();
// send_query и receive_answer реализует server26, проверяя номер и таймаут.
send_query(transaction_id, "honoka:auth", nonce).await?;
let answer: Vec<u8> = receive_answer(transaction_id).await?;
let accounts = auth26::Accounts::new(accounts_path);
let name = login_name.to_owned();
tokio::task::spawn_blocking(move || accounts.verify(&name, challenge, &answer))
    .await.map_err(|_| "Проверка аккаунта недоступна.")??;
~~~

accounts_path — путь к тому же accounts.json, который использует proxy
(с учётом STATE_DIRECTORY). Нужен доступ только на чтение. В формате прокси
ключ находится в поле key объекта с именем в нижнем регистре.

Лаунчер задаёт только дочернему процессу HOKA26_NAME (ник входа),
HOKA26_KEY (64 hex символа ключа PBKDF2), HOKA26_IP (числовой адрес
в формате InetAddress.getHostAddress) и HOKA26_PORT. Не выводить окружение
в диагностику. Ключ доступен коду внутри JVM, запускать только доверенные моды.
Обработчик отвечает только указанному IP и порту. Содержимое ответа —
HMAC-SHA256 с декодированным ключом по ASCII honoka:auth/v1, нулевому байту,
ASCII нику в нижнем регистре, нулевому байту и 16 байтам вызова.
IP и порт не удостоверяют сервер криптографически. Нужен аутентифицированный
защищённый канал для защиты от активной ретрансляции. HMAC не шифрует трафик.

Тесты на синтетических данных выполняют cargo test -p auth26 и build.ps1
из loader26. В обоих используется один и тот же контрольный вектор.
Подключение в server26 и передача переменных лаунчером пока не реализованы.
