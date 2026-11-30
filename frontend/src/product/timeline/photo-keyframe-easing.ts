/** An easing value belongs to the interval starting at this key, not to the whole channel. */
export type PhotoKeyframeEasing = 'LINEAR' | 'SMOOTHSTEP'

export function easedKeyframeProgress(u: number, easing?: PhotoKeyframeEasing): number {
  return easing === 'SMOOTHSTEP' ? u * u * (3 - 2 * u) : u
}
