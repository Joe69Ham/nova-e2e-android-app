//! Nova: Abbruch-Test fuer Keystore-Migrationen.
//!
//! Eltern-Modus:  migration_kill parent <runs> <max_delay_ms> <work_dir>
//!   Fuer jeden Durchlauf: neuer DB-Pfad in <work_dir>, Kindprozess oeffnet die DB
//!   (Database::open inkl. run_migrations), Eltern toetet ihn nach zufaellig
//!   0..=max_delay_ms ms per SIGKILL, danach wird die DB im Elternprozess erneut geoeffnet.
//! Kind-Modus:    migration_kill child <db_path>
//!
//! Gezaehlt wird, ob das zweite Oeffnen scheitert (dauerhafter Fehler).

use std::{
    path::PathBuf,
    process::{Command, Stdio},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use core_crypto_keystore::{Database, DatabaseKey};

const KEY: [u8; 32] = [0x42; 32];

fn key() -> DatabaseKey {
    DatabaseKey::try_from(&KEY[..]).expect("valid key length")
}

fn open(path: &str) -> Result<(), String> {
    smol::block_on(async {
        Database::open(path, &key())
            .await
            .map(|_db| ())
            .map_err(|e| format!("{e} | {e:?}"))
    })
}

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        // xorshift64*
        self.0 ^= self.0 >> 12;
        self.0 ^= self.0 << 25;
        self.0 ^= self.0 >> 27;
        self.0.wrapping_mul(0x2545F4914F6CDD1D)
    }
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    match args.get(1).map(String::as_str) {
        Some("child") => {
            let path = &args[2];
            match open(path) {
                Ok(()) => std::process::exit(0),
                Err(e) => {
                    eprintln!("child open error: {e}");
                    std::process::exit(3)
                }
            }
        }
        Some("parent") => parent(&args),
        _ => {
            eprintln!("usage: migration_kill parent <runs> <max_delay_ms> <work_dir> | child <db_path>");
            std::process::exit(2)
        }
    }
}

fn parent(args: &[String]) {
    let runs: usize = args[2].parse().expect("runs");
    let max_delay: u64 = args[3].parse().expect("max_delay_ms");
    let work_dir = PathBuf::from(&args[4]);
    std::fs::create_dir_all(&work_dir).expect("work dir");
    let exe = std::env::current_exe().expect("current exe");

    let seed = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos() as u64 | 1;
    let mut rng = Rng(seed);
    println!("seed={seed} runs={runs} max_delay_ms={max_delay} work_dir={}", work_dir.display());

    // Referenz: wie lange dauert ein vollstaendiges Oeffnen (frische DB) im Kindprozess?
    {
        let p = work_dir.join("reference.db");
        let t = Instant::now();
        let st = Command::new(&exe).arg("child").arg(&p).status().expect("spawn ref");
        println!("reference child full open: {:?} exit={st}", t.elapsed());
    }

    let start = Instant::now();
    let (mut killed, mut finished_before_kill, mut child_err) = (0usize, 0usize, 0usize);
    let (mut reopen_ok, mut reopen_fail, mut dup_or_exists) = (0usize, 0usize, 0usize);
    let mut killed_fail = 0usize;
    let mut third_fail = 0usize;
    let mut samples: Vec<String> = Vec::new();

    for i in 0..runs {
        let db = work_dir.join(format!("run-{i:04}.db"));
        let delay = rng.next() % (max_delay + 1);
        let mut child = Command::new(&exe)
            .arg("child")
            .arg(&db)
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .expect("spawn child");
        std::thread::sleep(Duration::from_millis(delay));
        let was_killed = match child.try_wait().expect("try_wait") {
            Some(st) => {
                if st.success() {
                    finished_before_kill += 1;
                } else {
                    child_err += 1;
                }
                false
            }
            None => {
                child.kill().expect("SIGKILL"); // std: SIGKILL auf Unix
                let _ = child.wait();
                killed += 1;
                true
            }
        };

        // Zweites Oeffnen (im Elternprozess, ohne Abbruch)
        let db_s = db.to_str().unwrap();
        match open(db_s) {
            Ok(()) => reopen_ok += 1,
            Err(e) => {
                reopen_fail += 1;
                if was_killed {
                    killed_fail += 1;
                }
                let lower = e.to_lowercase();
                if lower.contains("duplicate column") || lower.contains("already exists") {
                    dup_or_exists += 1;
                }
                // dauerhaft? drittes Oeffnen
                let third_err = open(db_s).is_err();
                if third_err {
                    third_fail += 1;
                }
                let third = if third_err { "third open also fails" } else { "third open ok" };
                if samples.len() < 10 {
                    let short: String = e.split(" | ").next().unwrap_or("").chars().take(160).collect();
                    samples.push(format!("run {i} delay={delay}ms killed={was_killed}: {short} [{third}]"));
                }
            }
        }
    }

    println!("elapsed={:?}", start.elapsed());
    println!(
        "RESULT runs={runs} killed_mid_open={killed} finished_before_kill={finished_before_kill} child_error={child_err} \
         reopen_ok={reopen_ok} reopen_fail={reopen_fail} (of killed: {killed_fail}) duplicate_or_already_exists={dup_or_exists} permanent_third_open_fails={third_fail}"
    );
    for s in samples {
        println!("SAMPLE {s}");
    }
}
