import type { CutEvidence, CutFramePair, CutPin } from '../../api/source-cut-candidates'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import type { StepProposalBasis } from './proposal-basis'
import type { ProjectedClip } from './timeline-projection'
import { add, compare, formatRational as f, multiply, parseRational, subtract } from './trim'

export function assertSplitEvidence(evidence: CutEvidence, pin: CutPin, clip: ProjectedClip) {
  const exactPin = (Object.keys(pin) as (keyof CutPin)[]).every(key => pin[key] === evidence.pin[key])
  if (!exactPin || evidence.mediaAssetId !== clip.mediaAssetId || evidence.artifactId !== clip.artifactId
      || evidence.sourceDigest !== clip.contentDigest || evidence.streamId !== clip.mediaStreamId
      || evidence.sourceStart !== f(clip.sourceStart) || evidence.sourceEnd !== f(clip.sourceEnd)) {
    throw new Error('Cut evidence does not match the current saved clip.')
  }
}

export function splitDetails(pair: CutFramePair, clip: ProjectedClip) {
  const split = parseRational(pair.splitTimelineTime)!
  const sourceDelta = multiply(subtract(split, clip.start), clip.rate)
  const reversed = clip.direction === 'REVERSE'
  const boundary = reversed ? subtract(clip.sourceEnd, sourceDelta) : add(clip.sourceStart, sourceDelta)
  const pts = reversed ? pair.before.nativePts : pair.after.nativePts
  const tick = parseRational(pair.evidence.timeBase)!
  const playback = subtract(multiply(parseRational(pts)!, tick), parseRational(pair.evidence.playbackOrigin)!)
  const before = parseRational(pair.before.presentationTimestamp)!
  const after = parseRational(pair.after.presentationTimestamp)!
  if (compare(split, clip.start) <= 0 || compare(split, clip.end) >= 0
      || compare(boundary, clip.sourceStart) <= 0 || compare(boundary, clip.sourceEnd) >= 0
      || compare(playback, boundary) !== 0 || pair.boundaryPts !== pts
      || compare(before, multiply(parseRational(pair.before.nativePts)!, tick)) !== 0
      || compare(after, multiply(parseRational(pair.after.nativePts)!, tick)) !== 0
      || (reversed ? compare(before, after) <= 0 : compare(before, after) >= 0)) {
    throw new Error('The frame pair does not describe an interior split for this clip.')
  }
  return { boundary: f(boundary), split: f(split),
    leftSource: reversed ? [f(boundary), f(clip.sourceEnd)] : [f(clip.sourceStart), f(boundary)],
    rightSource: reversed ? [f(clip.sourceStart), f(boundary)] : [f(boundary), f(clip.sourceEnd)] }
}

export function splitDraft(pair: CutFramePair, clip: ProjectedClip, rightClipId: string) {
  const { split, leftSource, rightSource } = splitDetails(pair, clip)
  const step: SemanticStep = { definitionId: 'timeline.clip.split', target: { clipId: clip.clipId },
    parameters: { splitTimelineTime: split, rightClipId } }
  const e = pair.evidence
  const framePair = {
    format: 'cut-frame-pair.v1' as const, artifactId: e.artifactId, contentDigest: e.sourceDigest, streamId: e.streamId,
    sourceStart: f(parseRational(e.sourceStart)!), sourceEnd: f(parseRational(e.sourceEnd)!),
    playbackOrigin: f(parseRational(e.playbackOrigin)!), timeBase: f(parseRational(e.timeBase)!),
    boundaryPts: BigInt(pair.boundaryPts).toString(), beforePts: BigInt(pair.before.nativePts).toString(),
    afterPts: BigInt(pair.after.nativePts).toString(),
  }
  const { format, artifactId, contentDigest, streamId, sourceStart, sourceEnd, playbackOrigin, timeBase,
    boundaryPts, beforePts, afterPts } = framePair
  const observation = [format, artifactId, contentDigest, streamId, sourceStart, sourceEnd,
    playbackOrigin, timeBase, boundaryPts, beforePts, afterPts, ''].join('\n')
  const proposalBasis: StepProposalBasis[] = [{ stepIndex: 0, source: 'DETECTED_SPLIT', labelOrigin: 'NOT_APPLICABLE',
    framePair, observation }]
  return { step, proposalBasis, ranges: [
    'Left timeline [' + f(clip.start) + ', ' + split + ') s · source [' + leftSource.join(', ') + ') s',
    'Right timeline [' + split + ', ' + f(clip.end) + ') s · source [' + rightSource.join(', ') + ') s',
  ] }
}
