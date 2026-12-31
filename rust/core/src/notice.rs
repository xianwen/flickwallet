#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NoticeEvent {
    Arrived,
    Confirmed,
    Gone,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NoticeScreen {
    Background,
    Visible,
    Locked,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SystemAction {
    Nothing,
    Post,
    UpdateInPlace,
    Cancel,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct NoticeRoute {
    pub system: SystemAction,
    pub snack: bool,
}

#[uniffi::export]
pub fn notice_route(event: NoticeEvent, screen: NoticeScreen, allowed: bool) -> NoticeRoute {
    let quiet = NoticeRoute { system: SystemAction::Nothing, snack: false };
    match event {
        NoticeEvent::Arrived => match screen {
            NoticeScreen::Background if allowed => NoticeRoute { system: SystemAction::Post, snack: false },
            _ => quiet,
        },
        NoticeEvent::Confirmed => {
            NoticeRoute { system: SystemAction::UpdateInPlace, snack: allowed && screen == NoticeScreen::Visible }
        }
        NoticeEvent::Gone => NoticeRoute { system: SystemAction::Cancel, snack: false },
    }
}

#[uniffi::export]
pub fn notice_snack_count(showing: u32, arrived: u32) -> u32 {
    showing.saturating_add(arrived)
}

#[uniffi::export]
pub fn notice_identity(account_name: Option<String>, concealed: bool) -> Option<String> {
    if concealed {
        return None;
    }
    account_name.map(|n| n.trim().to_owned()).filter(|n| !n.is_empty())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_new_reaches_the_shade_while_flick_is_open() {
        for screen in [NoticeScreen::Visible, NoticeScreen::Locked] {
            for allowed in [true, false] {
                assert_eq!(notice_route(NoticeEvent::Arrived, screen, allowed).system, SystemAction::Nothing);
            }
        }
    }

    #[test]
    fn only_a_visible_confirmation_shows_the_snackbar() {
        for screen in [NoticeScreen::Background, NoticeScreen::Visible, NoticeScreen::Locked] {
            for event in [NoticeEvent::Arrived, NoticeEvent::Confirmed, NoticeEvent::Gone] {
                for allowed in [true, false] {
                    let want = event == NoticeEvent::Confirmed && screen == NoticeScreen::Visible && allowed;
                    assert_eq!(notice_route(event, screen, allowed).snack, want, "{event:?} {screen:?} {allowed}");
                }
            }
        }
    }

    #[test]
    fn the_count_never_overflows() {
        assert_eq!(notice_snack_count(u32::MAX, 1), u32::MAX);
    }
}
