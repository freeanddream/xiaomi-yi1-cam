mod app;
mod labels;
mod live_view;
mod wifi;
mod yi_protocol;

use app::YiCamApp;
use eframe::egui;

fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([1080.0, 700.0])
            .with_min_inner_size([840.0, 560.0]),
        ..Default::default()
    };

    eframe::run_native(
        "샤오미 Yi 1세대 제어기",
        options,
        Box::new(|cc| Ok(Box::new(YiCamApp::new(cc)))),
    )
}
