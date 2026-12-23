//! The overview graphs of all backbones in one answer (`GET /api/connected/overview`): packets per minute, nodes heard
//! in the last hour, radio time of the gateways and delivery, in buckets that depend on the range. A bucket without
//! rows is not sent, so a gap stays a gap.

use super::State;
use super::history::{self, History, Row};
use serde_json::{Value, json};
use std::collections::BTreeMap;

/// What the overview needs from one backbone.
pub struct Input<'a> {
    pub id: String,
    pub name: String,
    pub state: State,
    pub history: &'a History,
}

/// `(step, deliveryStep)` in seconds for a range in minutes; `None` for a range that is not offered.
pub fn steps(minutes: u64) -> Option<(u32, u32)> {
    Some(match minutes {
        60 => (60, 900),
        360 => (300, 900),
        1440 => (900, 900),
        10_080 => (7_200, 7_200),
        43_200 => (28_800, 28_800),
        _ => return None,
    })
}

/// The rows of `[from, to)` folded into buckets of `step` seconds.
fn buckets(history: &History, from: u32, to: u32, step: u32) -> BTreeMap<u32, Row> {
    let mut out: BTreeMap<u32, Row> = BTreeMap::new();
    for (_, row) in history.coarse.range(from..to).chain(history.fine.range(from..to)) {
        let bucket = row.t - row.t % step;
        match out.get_mut(&bucket) {
            Some(sum) => {
                for i in 0..history::FIELDS.len() {
                    // Nodes heard is a level: the highest of the bucket.
                    sum.v[i] = if history::FIELDS[i] == "nodes" { sum.v[i].max(row.v[i]) } else { history::fold(i, sum.v[i], row.v[i]) };
                }
                sum.n += row.n;
            }
            None => {
                out.insert(bucket, Row { t: bucket, ..row.clone() });
            }
        }
    }
    out
}

/// Rounds to one decimal.
fn one_decimal(x: f64) -> f64 {
    (x * 10.0).round() / 10.0
}

/// The index of a history field by name; 0 if there is none.
fn at(name: &str) -> usize {
    history::FIELDS.iter().position(|f| *f == name).unwrap_or(0)
}

/// The graphs of every input for a range of `minutes`: packets per minute, nodes heard, radio time and delivery per
/// bucket. `None` for a range that is not offered.
pub fn build(inputs: &[Input], minutes: u64, now: u64) -> Option<Value> {
    let (step, delivery_step) = steps(minutes)?;
    // The current minute is not finished: it is left out.
    let to = (now.min(u32::MAX as u64) as u32) / 60 * 60;
    let start = to.saturating_sub((minutes * 60) as u32);
    let from = start / step * step;
    let list: Vec<Value> = inputs.iter().map(|i| {
        let (rx, tx, data, acks) = (at("rx"), at("tx"), at("dataSeen"), at("acksMatched"));
        let points: Vec<Value> = buckets(i.history, from, to, step).values().filter(|r| r.n > 0).map(|r| {
            let nodes = Some(r.v[history::NODES_HOUR]).filter(|v| *v != history::UNKNOWN);
            let radio = Some(r.v[history::RADIO]).filter(|v| *v != history::UNKNOWN).map(|v| v as f64 / 100.0);
            json!([r.t, one_decimal((r.v[rx] as f64 + r.v[tx] as f64) / r.n as f64), nodes, radio])
        }).collect();
        let delivery: Vec<Value> = buckets(i.history, start / delivery_step * delivery_step, to, delivery_step).values().filter(|r| r.v[data] > 0).map(|r| {
            json!([r.t, one_decimal((r.v[acks] as f64 / r.v[data] as f64 * 100.0).min(100.0)), r.v[data]])
        }).collect();
        json!({"id": i.id, "name": i.name, "local": i.id == crate::access::store::LOCAL, "state": i.state.id(), "historyFrom": i.history.oldest(), "points": points, "delivery": delivery})
    }).collect();
    Some(json!({"now": now, "from": from, "to": to, "step": step, "deliveryStep": delivery_step, "backbones": list}))
}
