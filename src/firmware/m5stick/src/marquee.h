#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

namespace karr {

// Horizontal marquee window for a list row whose label is too long to fit.
//
// Returns at most `maxChars` glyphs of `label`:
//   * If the label already fits (`label.size() <= maxChars`), it is returned
//     unchanged -- callers use this for every non-scrolling row.
//   * Otherwise the label is laid out on a loop of `label` followed by `gap`
//     spaces, held at the start for `holdMs`, then advanced one glyph every
//     `stepMs` and wrapped around the loop so it scrolls continuously.
//
// `elapsedMs` is the time since this label became the scrolling row; the
// caller owns that clock (so a newly highlighted row restarts from 0). The
// function is pure -- no time source of its own -- so it is unit-tested on the
// host. `stepMs == 0` and `gap == 0` are handled without dividing by zero or
// reading past the loop.
std::string marqueeSlice(const std::string& label, std::size_t maxChars,
                         std::uint32_t elapsedMs, std::uint32_t holdMs,
                         std::uint32_t stepMs, std::size_t gap);

} // namespace karr
