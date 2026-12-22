//! "Erase waiting mail" on the server dashboard: throws away the letters this post office holds for others.
//!
//! Only the mailbox (`mailbox.bin`) is touched: not the file mailbox, message history, telemetry, the trail or the
//! audit log. Copies at other post offices stay there and can be fetched again.

use super::*;
use crate::MailErased;

impl Node {
    /// Removes every waiting letter and says how much it was. Nothing is removed if the empty mailbox cannot be
    /// saved, because the letters would then come back at the next restart.
    pub(super) fn erase_waiting_mail(&mut self) -> Result<MailErased, String> {
        let kept = std::mem::take(&mut self.mailbox);
        let erased = MailErased {
            people: kept.values().filter(|m| !m.is_empty()).count() as u64,
            letters: kept.values().map(|m| m.len() as u64).sum(),
            bytes: kept.values().flat_map(|m| m.values()).map(|m| m.sealed.len() as u64).sum(),
        };
        if !self.save_mailbox() {
            self.mailbox = kept;
            return Err("The mail could not be erased: the server could not write its data folder.".into());
        }
        // A copy kept of a damaged mailbox file holds letters too.
        let _ = fs::remove_file(self.data_dir.join("mailbox.bin.damaged"));
        self.mail_retry.clear();
        self.mail_flying.clear();
        self.mail_alias.clear();
        for m in self.outbox.values_mut() {
            m.held = false;
        }
        self.update_tim();
        crate::debug::push("mail", serde_json::json!({"op": "erased", "letters": erased.letters, "people": erased.people}));
        self.log(format!("post office: {} waiting letter(s) erased from the dashboard", erased.letters));
        Ok(erased)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn erasing_empties_the_mailbox_on_disk_and_counts_what_went() {
        let dir = std::env::temp_dir().join(format!("maarse-erase-mail-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        fs::write(dir.join("mailbox.bin.damaged"), b"old letters").unwrap();
        fs::write(dir.join(crate::audit::FILE), b"kept").unwrap();
        let mut n = Node::new(&super::super::file_interop_tests::cfg(dir.clone())).unwrap();
        for (who, id, len) in [(1u8, 1u64, 40usize), (1, 2, 60), (2, 3, 100)] {
            n.mailbox.entry(Address([who; 16])).or_default().insert(id, Mail { sealed: vec![who; len], stored: SystemTime::now(), via: None });
        }
        assert!(n.save_mailbox());
        assert_eq!(n.erase_waiting_mail(), Ok(MailErased { people: 2, letters: 3, bytes: 200 }));
        assert!(n.mailbox.is_empty());
        assert_eq!(fs::read(dir.join("mailbox.bin")).unwrap(), Vec::<u8>::new());
        assert!(!dir.join("mailbox.bin.damaged").exists());
        assert_eq!(fs::read(dir.join(crate::audit::FILE)).unwrap(), b"kept", "protected files are left alone");
        assert_eq!(n.erase_waiting_mail(), Ok(MailErased::default()));
        let _ = fs::remove_dir_all(&dir);
    }
}
