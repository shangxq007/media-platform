# Constant-rate editing and source sound

Select a trimmed, forward-playing video clip, enter a positive exact rate
between 1/4× and 4×, and choose whether its embedded sound follows the picture
or is muted. Preview displays the authorized server candidate on the normal
timeline player. Confirm applies the exact reviewed Batch v2 digest. The
source trim does not change, and the clip keeps its timeline start.

## Timing and audio

For the existing explicit FORWARD direction, timeline time t maps to source
time S + (t − T)r, where S is the source in-point, T is the timeline start
and r is the positive source-seconds-per-timeline-second rational. The new
timeline duration is (source out − source in) / r. Intervals are half-open.
Presentation chooses the last native frame whose source PTS is not later than
that mapped source instant. Formal composed non-unit-rate pictures use the
authored output frame grid. Incompatible transition timing still fails closed.

The operation reuses the existing rate and audio mute operations. A follow
choice creates or unmutes just the selected picture's explicit AudioRoute.
Mute changes that same route, with no change to other routes, their
placements, gain or balance. A picture with no embedded audio can change
rate without adding a route. Embedded selection requires an unambiguous
single audio stream. Independently routed audio still uses its own unit-rate
clock. Variable speed and pitch controls are outside this path.

Follow is **varispeed**, not pitch-preserving time stretch. Web Audio plays
the selected source buffer on the clip clock at the same ratio. BMF evaluates
output sample times in the exact source window on a 48 kHz stereo lattice,
using bounded streaming interpolation and a low-pass before acceleration.
A 300 Hz source tone therefore plays at 450 Hz at 3/2×. The physical sample
window carries the lowered forward ratio. Unit-rate windows keep their
existing canonical bytes; providers without this lowering reject retimed
windows rather than silently producing unit-rate media. A range uses the
same source clock, intersected with the requested revision-pinned extent.

The audio plan carries the authored exclusive trim end separately from the
requested source span. An integer source position reads its sample directly.
Fractional positions use the next contiguous in-trim sample, regardless of
decoder packetization. If that next timestamp is at or past the authored
end, the resampler holds the last in-trim sample. An interior export edge
does not apply that hold rule. A missing interval is not filled or
interpolated across. Codec padding is separate from the authored PCM count.

## Baseline behavior retained

Before this feature, the canonical rate and direction operations could
already represent forward or reverse constant-rate placements. The browser
already mapped forward picture time and sought reverse pictures by the
existing reverse coordinate rule. Its audio scheduling was limited to
forward 1×. The formal sample window could already identify the exact
source interval, including the bounds of reverse windows, but composed
materialization rejected non-unit mappings, and the BMF decode path did not
resample for a forward rate. Embedded sound continues to require an explicit
route. This feature does not add composed reverse picture or reverse audio
support and does not change the existing reverse sampling or editing rules.
