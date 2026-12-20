use mc189_module_api::*;
use serde_json::{json, Value};
use std::{
    collections::{HashMap, VecDeque},
    io::Write,
    sync::Mutex,
    time::{SystemTime, UNIX_EPOCH},
};
const WORDS: &[(&str, &str)] = &[
    ("ЛЕС", "Там растут деревья"),
    ("СЫР", "Молочный продукт с дырками"),
    ("ЛУК", "Оружие со стрелами"),
    ("ТИГР", "Полосатый хищник"),
    ("МОРЕ", "Солёная вода до горизонта"),
    ("ЛУНА", "Спутник Земли"),
    ("КРАБ", "У него клешни"),
    ("СНЕГ", "Зимние осадки"),
    ("СЛОН", "У него хобот"),
    ("ЛИСА", "Рыжая хитрюга"),
    ("ОКНО", "Источник дневного света в комнате"),
    ("ЗОНТ", "Защита от дождя"),
    ("ПАУК", "Восемь ног"),
    ("ПОЛЕ", "Там сеют пшеницу"),
    ("ЗАМОК", "Крепость с башнями"),
    ("КОШКА", "Мурлыкает"),
    ("ФАКЕЛ", "Свет в пещере"),
    ("МЕТЛА", "Ею подметают пол"),
    ("ОКЕАН", "Больше моря"),
    ("МОРОЗ", "Сильный холод"),
    ("ТЕАТР", "Здесь играют спектакли"),
    ("СТАКАН", "Сосуд для воды"),
    ("БЕРЁЗА", "Дерево с белым стволом"),
    ("МОЛОКО", "Напиток от коровы"),
    ("КОСТЁР", "Горящие дрова на поляне"),
    ("КАРМАН", "Место для мелочей в одежде"),
    ("ЯБЛОКО", "Фрукт из сказки о Белоснежке"),
    ("СОЛНЦЕ", "Ближайшая звезда"),
    ("СНЕЖОК", "Шарик из снега"),
    ("РАДУГА", "Цветная дуга после дождя"),
    ("РАКЕТА", "Транспорт для полёта в космос"),
];
const KEYS: [&str; 3] = ["ЙЦУКЕНГШЩЗХЪ", "ФЫВАПРОЛДЖЭЁ", "ЯЧСМИТЬБЮ"];
fn now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}
fn pick(n: usize) -> usize {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .subsec_nanos() as usize
        / 100
        % n
}
fn marks(word: &str, guess: &str) -> Vec<usize> {
    let mut left: Vec<_> = word.chars().collect();
    let mut result = vec![0; left.len()];
    for (i, c) in guess.chars().enumerate() {
        if left[i] == c {
            result[i] = 2;
            left[i] = ' ';
        }
    }
    for (i, c) in guess.chars().enumerate() {
        if result[i] == 0 {
            if let Some(j) = left.iter().position(|&x| x == c) {
                left[j] = ' ';
                result[i] = 1;
            }
        }
    }
    result
}
const N: i32 = 16;
struct Game {
    name: String,
    snake: bool,
    tab: String,
    days: u64,
    page: usize,
    best: bool,
    word: usize,
    input: String,
    rows: Vec<String>,
    hint: bool,
    body: VecDeque<(i32, i32)>,
    dir: (i32, i32),
    next: (i32, i32),
    food: (i32, i32),
    running: bool,
    delay: usize,
    end: Option<bool>,
}
impl Game {
    fn new(name: String, snake: bool) -> Self {
        Self {
            name,
            snake,
            tab: "tab_play".into(),
            days: 0,
            page: 0,
            best: false,
            word: pick(WORDS.len()),
            input: String::new(),
            rows: vec![],
            hint: false,
            body: VecDeque::from([(8, 8), (7, 8), (6, 8)]),
            dir: (1, 0),
            next: (1, 0),
            food: (12, 8),
            running: false,
            delay: 0,
            end: None,
        }
    }
    fn id(&self) -> &'static str {
        if self.snake {
            "honoka_snake_lobby"
        } else {
            "honoka_slova_lobby"
        }
    }
    fn score(&self) -> usize {
        self.body.len() - 3
    }
    fn action(&mut self, a: &str) -> bool {
        if matches!(a, "tab_play" | "tab_stats" | "tab_top") {
            self.running = false;
            self.tab = a.into();
            self.page = 0;
            return true;
        }
        if self.tab == "tab_top" {
            match a {
                "period_week" => self.days = 7,
                "period_month" => self.days = 30,
                "period_all" => self.days = 0,
                "metric_best" => self.best = true,
                "metric_wins" => self.best = false,
                "page_up" => {
                    self.page = self.page.saturating_sub(1);
                    return true;
                }
                "page_down" => {
                    self.page += 1;
                    return true;
                }
                _ => return false,
            }
            self.page = 0;
            return true;
        }
        if (a == "start" && self.tab == "tab_play") || (a == "new" && self.end.is_some()) {
            *self = Self::new(self.name.clone(), self.snake);
            self.tab = "game".into();
            return true;
        }
        if self.tab != "game" || self.end.is_some() {
            return false;
        }
        if self.snake {
            let d = match a {
                "left" => (-1, 0),
                "right" => (1, 0),
                "up" => (0, -1),
                "down" => (0, 1),
                "toggle" => {
                    self.running = !self.running;
                    return true;
                }
                _ => return false,
            };
            if d != (-self.dir.0, -self.dir.1) {
                self.next = d;
                self.running = true;
            }
            return false;
        }
        let w = WORDS[self.word].0;
        match a {
            "backspace" => {
                self.input.pop();
            }
            "hint" => self.hint = true,
            "enter" if self.input.chars().count() == w.chars().count() => {
                let won = self.input == w;
                self.rows.push(std::mem::take(&mut self.input));
                if won || self.rows.len() == 6 {
                    self.end = Some(won)
                }
            }
            _ if a.chars().count() == 1
                && KEYS.iter().any(|k| k.contains(a))
                && self.input.chars().count() < w.chars().count() =>
            {
                self.input.push_str(a)
            }
            _ => return false,
        }
        true
    }
    fn step(&mut self) -> bool {
        if !self.running || self.end.is_some() {
            return false;
        }
        if self.delay > 0 {
            self.delay -= 1;
            return false;
        }
        self.delay = 5usize.saturating_sub(self.score() / 3).max(1);
        self.dir = self.next;
        let (x, y) = self.body[0];
        let h = (x + self.dir.0, y + self.dir.1);
        let grow = h == self.food;
        if !(0..N).contains(&h.0)
            || !(0..N).contains(&h.1)
            || self
                .body
                .iter()
                .take(self.body.len() - usize::from(!grow))
                .any(|&p| p == h)
        {
            self.end = Some(false);
            self.running = false;
            return true;
        }
        if !grow {
            self.body.pop_back();
        }
        self.body.push_front(h);
        if grow {
            let free: Vec<_> = (0..N * N)
                .map(|i| (i % N, i / N))
                .filter(|p| !self.body.contains(p))
                .collect();
            if free.is_empty() {
                self.end = Some(true);
                self.running = false
            } else {
                self.food = free[pick(free.len())]
            }
        }
        true
    }
}
fn file(snake: bool) -> &'static str {
    if snake {
        "module/snake/results.jsonl"
    } else {
        "module/slova/results.jsonl"
    }
}
#[derive(Default)]
struct State {
    games: HashMap<Player, Game>,
    history: [Vec<Value>; 2],
}
#[derive(Default)]
struct Minis(Mutex<State>);
impl State {
    fn change(&mut self, s: &Server, p: Player, action: Option<&str>) {
        let Some(g) = self.games.get_mut(&p) else {
            return;
        };
        let prev = g.end;
        if !match action {
            Some(a) => g.action(a),
            None => g.step(),
        } {
            return;
        }
        let hist = &mut self.history[g.snake as usize];
        if let (None, Some(win)) = (prev, g.end) {
            let v = if g.snake {
                json!({"name":g.name,"when":now(),"score":g.score(),"won":win})
            } else {
                json!({"player":g.name,"when":now(),"win":win})
            };
            let path = std::path::Path::new(file(g.snake));
            let res = std::fs::create_dir_all(path.parent().unwrap())
                .and_then(|_| {
                    std::fs::OpenOptions::new()
                        .create(true)
                        .append(true)
                        .open(path)
                })
                .and_then(|mut f| writeln!(f, "{v}"));
            if let Err(e) = res {
                s.log(&format!("Результат не записан: {e}"))
            }
            hist.push(v);
        }
        show(s, p, g, hist);
    }
}
impl Module for Minis {
    fn enable(&self, s: &Server) {
        for (i, c) in ["slova", "snake"].iter().enumerate() {
            s.register_command(c, if i == 0 { "Слова" } else { "Змейка" });
            if let Ok(data) = std::fs::read_to_string(file(i == 1)) {
                self.0.lock().unwrap().history[i] = data
                    .lines()
                    .filter_map(|l| serde_json::from_str(l).ok())
                    .collect();
            }
        }
    }
    fn command(&self, s: &Server, p: Player, cmd: &str, _: &str) -> bool {
        if !matches!(cmd, "slova" | "snake") {
            return false;
        }
        if let Some(name) = s.player_name(p) {
            let mut st = self.0.lock().unwrap();
            let g = Game::new(name, cmd == "snake");
            show(s, p, &g, &[]);
            st.games.insert(p, g);
        }
        true
    }
    fn quit(&self, _: &Server, p: Player) {
        self.0.lock().unwrap().games.remove(&p);
    }
    fn tick(&self, s: &Server) {
        let mut st = self.0.lock().unwrap();
        let active: Vec<_> = st
            .games
            .iter()
            .filter(|(_, g)| g.running)
            .map(|(&p, _)| p)
            .collect();
        for p in active {
            st.change(s, p, None)
        }
    }
    fn plugin_message(&self, s: &Server, p: Player, ch: &str, d: &[u8]) -> bool {
        if ch != "MC189|Minic" {
            return false;
        }
        if d.len() <= 64 {
            if let Some((id, a)) = std::str::from_utf8(d).ok().and_then(|x| x.split_once(' ')) {
                let mut st = self.0.lock().unwrap();
                if st.games.get(&p).is_some_and(|g| g.id() == id) {
                    if a == "close" {
                        st.games.remove(&p);
                    } else {
                        st.change(s, p, Some(a))
                    }
                }
            }
        }
        true
    }
}
module!(Minis, "minigames", "0.1.0");

#[derive(Default)]
struct Stats {
    played: u64,
    wins: u64,
    sum: u64,
    record: u64,
    streak: u64,
}
fn board(g: &Game, h: &[Value]) -> Vec<Value> {
    let mut e = vec![json!({"w":500,"h":390,"color":"#17181A","radius":12})];
    macro_rules! text{($x:expr,$y:expr,$t:expr)=>{e.push(json!({"type":"text","x":$x,"y":$y,"text":$t,"size":12,"color":"#FAFAFA"}))}}
    macro_rules! btn{($x:expr,$y:expr,$w:expr,$id:expr,$t:expr)=>{e.push(json!({"type":"button","id":$id,"action":"play","x":$x,"y":$y,"w":$w,"h":24,"text":$t,"size":11,"color":"#30343C","hover":"#458ADC","radius":5}))}}
    text!(
        20,
        16,
        if g.snake {
            "Змейка"
        } else {
            "СЛОВА"
        }
    );
    btn!(160, 10, 95, "tab_play", "Играть");
    btn!(260, 10, 120, "tab_stats", "Статистика");
    btn!(385, 10, 95, "tab_top", "Топ");
    match g.tab.as_str() {
        "tab_play" => {
            text!(45, 80, "Правила игры");
            let rules = if g.snake {
                [
                    "Собирай еду и расти. Скорость увеличивается.",
                    "Не врезайся в стены и свой хвост.",
                    "Стрелки или WASD для поворота.",
                    "Пробел для старта и паузы.",
                ]
            } else {
                [
                    "Угадай слово из 3–6 букв за шесть попыток.",
                    "Зелёный — буква на месте.",
                    "Жёлтый — есть в другом месте. Серый — нет.",
                    "Буквы могут повторяться.",
                ]
            };
            for (i, t) in rules.iter().enumerate() {
                text!(45, 128 + i * 30, t);
            }
            btn!(150, 300, 200, "start", "Начать игру");
        }
        "game" if g.snake => {
            let rows: Vec<String> = (0..N)
                .map(|y| {
                    (0..N)
                        .map(|x| {
                            let p = (x, y);
                            if p == g.food {
                                'R'
                            } else if p == g.body[0] {
                                'Y'
                            } else if g.body.contains(&p) {
                                'G'
                            } else {
                                'B'
                            }
                        })
                        .collect()
                })
                .collect();
            e.push(json!({"type":"pixels","x":28,"y":60,"w":288,"h":288,"rows":rows,"pal":{"B":"#22252A","G":"#22A748","Y":"#FFD63F","R":"#F04656"}}));
            text!(340, 80, format!("Очки  {}", g.score()));
            if let Some(win) = g.end {
                text!(
                    340,
                    120,
                    if win {
                        "Поле заполнено!"
                    } else {
                        "Игра окончена"
                    }
                );
                btn!(335, 200, 140, "new", "Играть снова");
            } else {
                btn!(384, 150, 42, "up", "↑");
                btn!(338, 178, 42, "left", "←");
                btn!(384, 178, 42, "down", "↓");
                btn!(430, 178, 42, "right", "→");
                btn!(
                    335,
                    236,
                    140,
                    "toggle",
                    if g.running {
                        "Пауза"
                    } else {
                        "Старт"
                    }
                );
                text!(335, 290, "Стрелки / WASD");
            }
        }
        "game" => {
            let (word, hint) = WORDS[g.word];
            let n = word.chars().count();
            let mut colors = HashMap::new();
            for i in 0..6 {
                let row = g.rows.get(i);
                let marked = row.map(|r| marks(word, r));
                let letters = if i == g.rows.len() {
                    &g.input[..]
                } else {
                    row.map(String::as_str).unwrap_or("")
                };
                for j in 0..n {
                    let x = 250 - 17 * n + j * 34;
                    let y = 45 + i * 31;
                    let c = letters.chars().nth(j);
                    let k = marked.as_ref().map_or(0, |m| m[j] + 1);
                    if let Some(c) = c {
                        let v = colors.entry(c).or_insert(0);
                        *v = k.max(*v);
                    }
                    e.push(json!({"x":x,"y":y,"w":30,"h":28,"radius":4,"color":(["#292D33","#535962","#B78000","#208542"][k])}));
                    if let Some(c) = c {
                        text!(x + 10, y + 7, c.to_string());
                    }
                }
            }
            if let Some(w) = g.end {
                text!(
                    155,
                    250,
                    format!(
                        "{}  {}",
                        if w {
                            "Слово угадано"
                        } else {
                            "Не угадано"
                        },
                        word
                    )
                );
                btn!(155, 300, 190, "new", "Играть снова");
            } else {
                for (i, row) in KEYS.iter().enumerate() {
                    for (j, c) in row.chars().enumerate() {
                        let t = c.to_string();
                        btn!(36 + j * 36, 243 + i * 28, 33, t, t);
                        e.last_mut().unwrap()["color"] = json!(
                            ["#30343C", "#535962", "#B78000", "#208542"]
                                [*colors.get(&c).unwrap_or(&0)]
                        );
                    }
                }
                btn!(36, 335, 116, "backspace", "Стереть");
                btn!(160, 335, 140, "hint", "Подсказка");
                btn!(310, 335, 150, "enter", "Ввод");
                if g.hint {
                    text!(36, 365, hint);
                }
            }
        }
        _ => {
            let mut all = HashMap::<String, Stats>::new();
            for v in h {
                let mut t = v["when"].as_u64().unwrap_or(0);
                if t > 1000000000000 {
                    t /= 1000
                }
                if g.tab == "tab_top" && g.days > 0 && now().saturating_sub(t) > g.days * 86400 {
                    continue;
                }
                let Some(name) = v[if g.snake { "name" } else { "player" }].as_str() else {
                    continue;
                };
                let a = all.entry(name.to_lowercase()).or_default();
                a.played += 1;
                if v[if g.snake { "won" } else { "win" }] == true {
                    a.wins += 1;
                    a.streak += 1
                } else {
                    a.streak = 0
                }
                let pts = if g.snake {
                    v["score"].as_u64().unwrap_or(0).min(256)
                } else {
                    a.streak
                };
                a.sum += pts;
                a.record = a.record.max(pts);
            }
            if g.tab == "tab_stats" {
                let a = all.entry(g.name.to_lowercase()).or_default();
                for (i, t) in [
                    format!("Сыграно  {}", a.played),
                    format!("Побед  {}  ({}%)", a.wins, 100 * a.wins / a.played.max(1)),
                    format!("Поражений  {}", a.played - a.wins),
                    format!("Рекорд  {}", a.record),
                    if g.snake {
                        format!("Средний счёт  {}", a.sum / a.played.max(1))
                    } else {
                        format!("Текущая серия  {}", a.streak)
                    },
                ]
                .iter()
                .enumerate()
                {
                    text!(100, 95 + i * 38, t);
                }
            } else {
                for (i, (id, t)) in [
                    ("period_week", "Неделя"),
                    ("period_month", "Месяц"),
                    ("period_all", "Всё время"),
                ]
                .iter()
                .enumerate()
                {
                    btn!(35 + i * 145, 53, 138, id, t);
                }
                if !g.snake {
                    btn!(110, 85, 130, "metric_wins", "Победы");
                    btn!(250, 85, 130, "metric_best", "Серия");
                }
                let mut list: Vec<_> = all
                    .into_iter()
                    .map(|(name, a)| {
                        (
                            std::cmp::Reverse(if g.snake || g.best { a.record } else { a.wins }),
                            name,
                        )
                    })
                    .collect();
                list.sort();
                if list.is_empty() {
                    text!(144, 180, "Пока нет результатов");
                }
                let offset = g.page.min(list.len().saturating_sub(1) / 8) * 8;
                for (i, (pts, name)) in list.iter().enumerate().skip(offset).take(8) {
                    text!(
                        78,
                        120 + (i - offset) * 26,
                        format!("{}.  {}   {}", i + 1, name, pts.0)
                    );
                }
                btn!(110, 340, 130, "page_up", "Назад");
                btn!(250, 340, 130, "page_down", "Далее");
            }
        }
    }
    e
}
fn show(s: &Server, p: Player, g: &Game, h: &[Value]) {
    let mut b = vec![1];
    serde_json::to_writer(
        &mut b,
        &json!({"id":g.id(),"w":500,"h":390,"els":board(g,h)}),
    )
    .unwrap();
    s.send_plugin(p, "MC189|Canvas", &b);
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn repeated() {
        assert_eq!(marks("ТЕАТР", "ТТТТТ"), [2, 0, 0, 2, 0]);
        assert_eq!(marks("ЛЕС", "СЕЛ"), [1, 2, 1]);
    }
    #[test]
    fn words() {
        for (i, (w, _)) in WORDS.iter().enumerate() {
            let mut g = Game::new("x".into(), false);
            g.action("start");
            g.word = i;
            for c in w.chars() {
                assert!(g.action(&c.to_string()));
            }
            g.action("enter");
            assert_eq!(g.end, Some(true));
            assert!(!g.action("enter"));
            assert!(board(&g, &[]).len() < 500)
        }
    }
    #[test]
    fn snake() {
        let mut g = Game::new("x".into(), true);
        g.action("start");
        g.action("left");
        assert!(!g.running);
        g.action("toggle");
        g.food = (9, 8);
        g.step();
        assert_eq!(g.score(), 1);
        g.action("toggle");
        assert!(!g.step());
        g.action("toggle");
        for _ in 0..60 {
            g.step();
        }
        assert_eq!(g.end, Some(false));
    }
}
