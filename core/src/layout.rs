//! Panel grid: the user picks up to four panels; the arrangement follows from how many
//! are shown, and dragging one panel onto another swaps them. Saved in the config.

/// Every panel that can be shown: (id, menu label), in default order.
pub const PANELS: [(&str, &str); 4] = [
    ("map", "Ground track"),
    ("sky", "Your sky"),
    ("downlink", "Downlink"),
    ("passes", "Upcoming passes"),
];

pub const MAX_VISIBLE: usize = 4;

pub fn default_visible() -> Vec<String> {
    PANELS[..MAX_VISIBLE].iter().map(|(id, _)| id.to_string()).collect()
}

/// Known ids only, no repeats, at most four, never empty.
pub fn sanitize(saved: &[String]) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for id in saved {
        if PANELS.iter().any(|(k, _)| k == id) && !out.contains(id) && out.len() < MAX_VISIBLE {
            out.push(id.clone());
        }
    }
    if out.is_empty() {
        default_visible()
    } else {
        out
    }
}

/// Show or hide a panel. Refuses to hide the last one or show a fifth.
pub fn toggle(visible: &mut Vec<String>, id: &str) -> bool {
    if let Some(i) = visible.iter().position(|v| v == id) {
        if visible.len() == 1 {
            return false;
        }
        visible.remove(i);
    } else {
        if visible.len() >= MAX_VISIBLE {
            return false;
        }
        visible.push(id.to_string());
    }
    true
}

/// Swap two shown panels. False when either is hidden or they are the same.
pub fn swap(visible: &mut [String], a: &str, b: &str) -> bool {
    let ia = visible.iter().position(|v| v == a);
    let ib = visible.iter().position(|v| v == b);
    match (ia, ib) {
        (Some(i), Some(j)) if i != j => {
            visible.swap(i, j);
            true
        }
        _ => false,
    }
}

/// Rows of the grid: 1 fills the space, 2 side by side, 3 as two on top and one across
/// the bottom, 4 as 2 × 2.
pub fn rows(visible: &[String]) -> Vec<&[String]> {
    match visible.len() {
        0..=2 => vec![visible],
        n => vec![&visible[..2], &visible[2..n.min(MAX_VISIBLE)]],
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(ids: &[&str]) -> Vec<String> {
        ids.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn arrangement_follows_panel_count() {
        assert_eq!(rows(&v(&["map"])), vec![&v(&["map"])[..]]);
        assert_eq!(rows(&v(&["map", "sky"])), vec![&v(&["map", "sky"])[..]]);
        assert_eq!(rows(&v(&["map", "sky", "fft"])), vec![&v(&["map", "sky"])[..], &v(&["fft"])[..]]);
        assert_eq!(rows(&default_visible()).len(), 2);
        assert!(rows(&default_visible()).iter().all(|r| r.len() == 2));
    }

    #[test]
    fn at_most_four_and_never_none() {
        let mut s = default_visible();
        assert!(toggle(&mut s, "map"));
        assert!(toggle(&mut s, "map"));
        assert_eq!(s, v(&["sky", "downlink", "passes", "map"]));
        let mut one = v(&["sky"]);
        assert!(!toggle(&mut one, "sky"));
        assert_eq!(sanitize(&v(&["bogus", "map", "map", "sky", "passes", "downlink"])),
                   v(&["map", "sky", "passes", "downlink"]));
        assert_eq!(sanitize(&[]), default_visible());
    }

    #[test]
    fn drag_swaps_two_shown_panels() {
        let mut s = default_visible();
        assert!(swap(&mut s, "map", "passes"));
        assert_eq!(s, v(&["passes", "sky", "downlink", "map"]));
        assert!(!swap(&mut s, "map", "bogus"));
        assert!(!swap(&mut s, "map", "map"));
    }
}
