//! Режим строителя: команда и состояние игроков; реальные возможности согласуются с ядром и клиентом.
use mc189_module_api::*;
use std::collections::HashSet;
use std::sync::Mutex;

const CHANNEL: &str = "MC189|HoBuild";
const PERM: &str = "hobuild";

fn requested_state(args: &str, active: bool) -> Option<bool> {
    match args.trim() { "" => Some(!active), "on" => Some(true), "off" => Some(false), _ => None }
}

#[derive(Default)]
struct HoBuild { enabled: Mutex<HashSet<Player>>, clients: Mutex<HashSet<Player>> }

impl Module for HoBuild {
    fn enable(&self, s: &Server) { s.register_command("hobuild", "режим строителя: вкл/выкл"); }

    fn disable(&self, s: &Server) {
        let players = match self.enabled.lock() {
            Ok(mut state) => state.drain().collect::<Vec<_>>(),
            Err(_) => Vec::new(),
        };
        for player in players { s.send_plugin(player, CHANNEL, &[0]); }
    }

    fn quit(&self, _s: &Server, p: Player) {
        if let Ok(mut state) = self.enabled.lock() { state.remove(&p); }
        if let Ok(mut clients) = self.clients.lock() { clients.remove(&p); }
    }

    fn plugin_message(&self, _s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel == "MC189|HoReset" {
            if let Ok(mut state) = self.enabled.lock() { state.remove(&p); }
            return true;
        }
        if channel != "MC189|HoHello" { return false; }
        if data == [1] { if let Ok(mut clients) = self.clients.lock() { clients.insert(p); } }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "hobuild" { return false; }
        if !s.has_perm(p, PERM) { s.send_message(p, "§cНет права hobuild."); return true; }
        if !self.clients.lock().map_or(false, |clients| clients.contains(&p)) {
            s.send_message(p, "§eОбновите загрузчик и переподключитесь для режима строителя."); return true;
        }
        let info = match s.player_info(p) { Some(i) => i, None => return true };
        if info.gamemode != 1 { s.send_message(p, "§eРежим строителя доступен в творческом режиме."); return true; }
        let next = match self.enabled.lock() {
            Ok(mut state) => {
                let active = state.contains(&p);
                let next = match requested_state(args, active) {
                    Some(next) => next,
                    None => { drop(state); s.send_message(p, "§e/hobuild [on|off]"); return true; }
                };
                if next { state.insert(p); } else { state.remove(&p); }
                next
            }
            Err(_) => { s.send_message(p, "§cОшибка режима строителя."); return true; }
        };
        if !s.send_plugin(p, CHANNEL, &[u8::from(next)]) {
            if let Ok(mut state) = self.enabled.lock() { state.remove(&p); }
            s.send_message(p, "§cНе удалось изменить режим строителя.");
            return true;
        }
        s.send_message(p, if next { "§aРежим строителя включён." } else { "§7Режим строителя выключен." });
        true
    }
}

module!(HoBuild, "hobuild", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn command_state() {
        assert_eq!(requested_state("", false), Some(true));
        assert_eq!(requested_state("", true), Some(false));
        assert_eq!(requested_state(" on ", true), Some(true));
        assert_eq!(requested_state("off", false), Some(false));
        assert_eq!(requested_state("on extra", false), None);
    }
}
