# Colour correction assessment

This note evaluates per-device colour correction for Einky panels. No colour
correction or per-ink calibration UI is implemented on this branch.

## Current behaviour

- Wire nibbles are fixed by the panel interface and `E0`; they are not a colour
  correction mechanism. Einky 3S uses the same six wire colours as `SIX`.
- Preview swatches and reduction targets come from generic OpenDisplay Spectra 6
  approximations. They were not measured on the individual Einky 3S panel.
- Nearest-colour reduction and error diffusion compare RGB values with a simple
  squared sRGB distance. Levels, brightness, and saturation only transform the
  input image before that selection. They cannot compensate for a specific
  panel's actual pigment response.

## Proposed meaning of colour correction

For each of the six physical inks (black, white, red, yellow, green, blue), the
user supplies the colour that the panel actually produces, either by manual
adjustment or by photographing displayed patches. Matching then uses those six
device-specific appearance values instead of generic swatches. The visible
result could get closer to the intended colours even though the wire format and
the pigments themselves do not change.

## Feasible first step: appearance palette calibration

Replace the six `appearanceRgb` values with a saved per-device profile, ideally
in a perceptual colour space such as CIE Lab. Manual RGB/Lab sliders for the six
inks are straightforward UI work. The reduction code would compare in Lab
(CIEDE2000 or Delta E 76) and diffusion should carry perceptual error rather
than independent clipped RGB channels. This is a moderate change confined to
preview and reduction; transfer bytes and existing wire codes stay untouched.

Limits:

- It optimizes the choice and mixture of available inks; it cannot make a
  pigment display colours outside its achievable gamut.
- Manual swatches are only as accurate as the user's reference and viewing
  conditions. They should be treated as an appearance preference unless
  measured under controlled conditions.
- Dithering approximates colours with clusters of six inks. The perceived mix
  also depends on viewing distance, illumination, panel non-linearity, and
  pattern, so independent single-ink swatches are still an approximation.

## Camera-based calibration

Photographing the actual six swatches could reduce manual effort, but automatic
colour extraction is unreliable without controls: phone auto white balance,
exposure/tone mapping, ambient light, shadows, viewing angle, and reflections
all alter the captured RGB values. A practical assisted flow would need a
guided framing guide, locked exposure and white balance (where supported), a
known white/grey reference in frame, and a final manual confirmation of the six
sampled colours. That is substantially more work than manual swatches and
still produces approximate sRGB/Lab values rather than a full device model.

## Full colour management

A colorimetric workflow would characterize each ink and their halftone
mixtures with a spectrophotometer, build a device RGB/Lab lookup or spectral
mixing model, then transform input colours into the panel gamut. E-paper ink
mixing is non-linear and spatially limited, so this needs controlled hardware
measurement for each panel family and firmware. It is not practical for the
current app and would be a separate colour-management project, not part of the
three-value image adjustments.

## Recommendation

Defer real correction for now. If it is revisited, start with an optional
per-device six-swatch appearance palette (manual sRGB/Lab targets and Lab-based
reduction). Treat camera automation and full ICC-style calibration as later,
research-heavy work. The best next experiment would compare the current
generic swatches with manually measured swatches on one Einky 3S and verify
whether dithering choices visibly improve before building capture tooling.
