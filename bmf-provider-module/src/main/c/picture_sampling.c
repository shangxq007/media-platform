/* Pixel-centre inverse affine mapping with bilinear premultiplied-alpha filtering.
 * The caller supplies one decoded RGBA plane and one separately owned output frame. */
#include <math.h>
#include <stdint.h>
#include <stddef.h>

static uint8_t channel(double value) {
    return (uint8_t)nearbyint(fmin(255.0, fmax(0.0, value)));
}

void bmf_sample_rgba(const uint8_t *src, ptrdiff_t stride, int w, int h, uint8_t *out,
                     int width, int height, double px, double py, double dx, double dy,
                     double cs, double sn, double pivot_x, double pivot_y, double alpha) {
    for (int row = 0; row < height; ++row) {
        double y = row + 0.5 - py;
        for (int col = 0; col < width; ++col, out += 4) {
            double x = col + 0.5 - px;
            double u = (pivot_x + (cs*x + sn*y)/dx)*w;
            double v = (pivot_y + (cs*y - sn*x)/dy)*h;
            int inside = u >= 0 && u < w && v >= 0 && v < h;
            u = fmin(w-1, fmax(0, u-0.5));
            v = fmin(h-1, fmax(0, v-0.5));
            int x0 = (int)u, y0 = (int)v;
            int x1 = x0+1 < w ? x0+1 : x0, y1 = y0+1 < h ? y0+1 : y0;
            const uint8_t *p[] = {src+y0*stride+4*x0,src+y1*stride+4*x0,
                                  src+y0*stride+4*x1,src+y1*stride+4*x1};
            double fx = u-x0, fy = v-y0;
            double weight[] = {(1-fx)*(1-fy)*p[0][3],(1-fx)*fy*p[1][3],
                               fx*(1-fy)*p[2][3],fx*fy*p[3][3]};
            double coverage = weight[0]+weight[1]+weight[2]+weight[3];
            for (int c = 0; c < 3; ++c)
                out[c] = channel((weight[0]*p[0][c]+weight[1]*p[1][c]+
                                  weight[2]*p[2][c]+weight[3]*p[3][c])/fmax(coverage,1e-12));
            out[3] = channel(inside ? coverage*alpha : 0);
        }
    }
}
