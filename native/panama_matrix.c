#include "panama_matrix.h"

#include <math.h>
#include <stddef.h>

#ifndef M_SQRT1_2
#define M_SQRT1_2 0.70710678118654752440
#endif

static inline double pm_norm_cdf(double x) {
    return 0.5 * erfc(-x * M_SQRT1_2);
}

PM_EXPORT void vec_add_f32(const float* restrict a, const float* restrict b, float* restrict out, int n) {
    for (int i = 0; i < n; i++) {
        out[i] = a[i] + b[i];
    }
}

PM_EXPORT void vec_mul_f32(const float* restrict a, const float* restrict b, float* restrict out, int n) {
    for (int i = 0; i < n; i++) {
        out[i] = a[i] * b[i];
    }
}

/*
 * Cache-friendly i-p-j matrix multiplication: C[m x n] = A[m x k] * B[k x n].
 * Row-major contiguous traversal of B[p, j] and C[i, j] enables compiler AVX2 auto-vectorization.
 */
PM_EXPORT void matmul_f32(const float* restrict a, const float* restrict b, float* restrict out, int m, int k, int n) {
    for (int i = 0; i < m; i++) {
        float* c_row = out + (size_t)i * (size_t)n;
        for (int j = 0; j < n; j++) {
            c_row[j] = 0.0f;
        }
        for (int p = 0; p < k; p++) {
            const float a_ip = a[(size_t)i * (size_t)k + (size_t)p];
            const float* b_row = b + (size_t)p * (size_t)n;
            for (int j = 0; j < n; j++) {
                c_row[j] += a_ip * b_row[j];
            }
        }
    }
}

static inline float pm_bs_price(float s_f, float k_f, float r_f, float sigma_f, float t_f, int is_call) {
    double s = (double)s_f;
    double k = (double)k_f;
    double r = (double)r_f;
    double sigma = (double)sigma_f;
    double t = (double)t_f;

    if (t <= 0.0) {
        double intrinsic = is_call ? (s - k) : (k - s);
        return (float)(intrinsic > 0.0 ? intrinsic : 0.0);
    }
    double df = exp(-r * t);
    if (sigma <= 0.0) {
        double fwd = is_call ? (s - k * df) : (k * df - s);
        return (float)(fwd > 0.0 ? fwd : 0.0);
    }
    double vol_sqrt_t = sigma * sqrt(t);
    double d1 = (log(s / k) + (r + 0.5 * sigma * sigma) * t) / vol_sqrt_t;
    double d2 = d1 - vol_sqrt_t;
    if (is_call) {
        return (float)(s * pm_norm_cdf(d1) - k * df * pm_norm_cdf(d2));
    } else {
        return (float)(k * df * pm_norm_cdf(-d2) - s * pm_norm_cdf(-d1));
    }
}

PM_EXPORT void bs_call_batch_f32(
    const float* restrict spots,
    const float* restrict strikes,
    const float* restrict rates,
    const float* restrict vols,
    const float* restrict expiries,
    float* restrict out,
    int n
) {
    for (int i = 0; i < n; i++) {
        out[i] = pm_bs_price(spots[i], strikes[i], rates[i], vols[i], expiries[i], 1);
    }
}

PM_EXPORT void bs_put_batch_f32(
    const float* restrict spots,
    const float* restrict strikes,
    const float* restrict rates,
    const float* restrict vols,
    const float* restrict expiries,
    float* restrict out,
    int n
) {
    for (int i = 0; i < n; i++) {
        out[i] = pm_bs_price(spots[i], strikes[i], rates[i], vols[i], expiries[i], 0);
    }
}
