#ifndef KARR_LOGO_H
#define KARR_LOGO_H

// Embedded project logo (skull-and-key mark) -- the FULL artwork (skull
// plus the whole key shaft), not just the skull alone (an earlier
// revision cropped to the skull only, reasoning the full tall/narrow
// image wouldn't read legibly at this screen's size; the user asked
// explicitly for the full key with "some black around it" instead, which
// the narrow source aspect ratio naturally provides once scaled to fit --
// see the derivation below). Source: the logo file the user attached,
// trimmed to its content bounding box (removing only the surrounding
// pure-black margin, keeping the whole skull+key), then scaled to
// 80x210 preserving its ~0.38 width/height aspect ratio and re-exported
// as a grayscale PNG (src/assets/logo.png -- kept alongside this
// generated header so the crop/scale can be redone from the same source
// if the logo ever changes).
//
// Embedded as raw PNG bytes (not a hand-packed bitmap): M5GFX/LovyanGFX
// bundles a PNG decoder (lgfx_pngle.c) and exposes it directly via
// LGFXBase::drawPng(data, len, x, y, maxWidth, maxHeight, ...) -- verified
// from the installed library source, not assumed -- so there is no
// bit-packing format to get wrong by hand. 8495 bytes; negligible against
// this firmware's free flash budget.

#include <cstddef>
#include <cstdint>

namespace karr {

constexpr int kLogoWidth = 80;
constexpr int kLogoHeight = 210;

extern const uint8_t kLogoPng[8495];
extern const size_t kLogoPngLength;

}  // namespace karr

#endif  // KARR_LOGO_H
