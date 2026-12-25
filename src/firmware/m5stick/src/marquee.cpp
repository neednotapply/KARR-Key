#include "marquee.h"

namespace karr {

std::string marqueeSlice(const std::string& label, std::size_t maxChars,
                         std::uint32_t elapsedMs, std::uint32_t holdMs,
                         std::uint32_t stepMs, std::size_t gap) {
  if (maxChars == 0) return std::string();
  if (label.size() <= maxChars) return label;

  // The scrolling loop is the label plus a run of `gap` spaces, so the end of
  // the text and its wrapped-around start never touch.
  const std::size_t trackLen = label.size() + gap;

  std::size_t offset = 0;
  if (stepMs != 0 && elapsedMs > holdMs) {
    offset = static_cast<std::size_t>((elapsedMs - holdMs) / stepMs) % trackLen;
  }

  std::string out;
  out.reserve(maxChars);
  for (std::size_t i = 0; i < maxChars; ++i) {
    const std::size_t pos = (offset + i) % trackLen;
    out.push_back(pos < label.size() ? label[pos] : ' ');
  }
  return out;
}

} // namespace karr
