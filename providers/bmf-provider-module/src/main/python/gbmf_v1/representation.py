import importlib
import sys
import bmf
ff = importlib.import_module('bmf.builder.ff_filter')



def main():
    source, output, operation, _, _, raster, turn, role, matrix, level = sys.argv[1:]
    w, h = raster.split('x')
    graph = bmf.graph({'hungry_check': 1})
    picture = graph.decode({'input_path': source, 'dec_params': {'threads': '2'}})['video']
    picture = ff.ff_filter(picture,'scale',w+':'+h+':flags=lanczos:in_color_matrix='+matrix+':in_range='+level+
                           ':out_color_matrix=bt601:out_range=tv')
    if role == 'MONOCHROME_MASTER_V1':
        picture = ff.ff_filter(picture, 'hue', 's=0')
    picture = ff.ff_filter(picture,'setsar','1')
    picture = ff.ff_filter(picture,'setparams','range=limited:colorspace=bt470bg:color_primaries=bt709:color_trc=bt709')
    picture = ff.ff_filter(picture, 'setpts', 'PTS-STARTPTS')
    params = {'codec':'libx264','pix_fmt':'yuv420p','threads':2,'preset':'veryfast',
              'crf': '27' if role == 'EDIT_PROXY_V1' else '9', 'bf':0,
              'x264-params':'range=tv:colorprim=bt709:transfer=bt709:colormatrix=bt470bg'}
    bmf.encode(picture,None,{'output_path':output,'format':'mp4','video_params':params,
                             'mux_params':{'movflags':'+write_colr'},'vsync':'vfr'}).run()


if __name__ == '__main__':
    main()
