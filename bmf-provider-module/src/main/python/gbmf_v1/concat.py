import importlib
import os
import sys
import bmf
ff = importlib.import_module('bmf.builder.ff_filter')



def main():
    count = int(sys.argv[1])
    inputs = sys.argv[2:2 + count]
    output = sys.argv[2 + count]
    duration = sys.argv[3 + count]
    rate, raster = sys.argv[4 + count:6 + count]
    print('BMF_GRAPH_START composite inputs=' + str(count), flush=True)
    graph = bmf.graph()
    clips = []
    for path in inputs:
        video = graph.decode({'input_path': path})['video']
        video = ff.setpts(video, 'PTS-STARTPTS')
        video = ff.scale(video, raster)
        video = ff.fps(video, rate)
        # BMF drops the final frame of every decoded/normalized segment; holding exactly one
        # frame restores the authored frame count without duplicating visible content.
        video = ff.ff_filter([video], 'tpad', stop='1', stop_mode='clone')
        clips.append(video)
    composed = clips[0] if len(clips) == 1 else ff.concat(*clips, n=len(clips), v=1, a=0)
    composed.encode(None, {'output_path': output, 'format': 'mp4',
                           'video_params': {'codec': 'libx264', 'pix_fmt': 'yuv420p'}}).run()
    if not os.path.isfile(output) or os.path.getsize(output) == 0:
        raise RuntimeError('BMF composite graph produced no media output')
    print('BMF_GRAPH_DONE composite expected=' + duration + ' size=' + str(os.path.getsize(output)), flush=True)


if __name__ == '__main__':
    main()
