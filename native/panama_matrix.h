#ifndef PANAMA_MATRIX_H
#define PANAMA_MATRIX_H

#ifdef _WIN32
  #define PM_EXPORT __declspec(dllexport)
#else
  #define PM_EXPORT __attribute__((visibility("default")))
#endif

#ifdef __cplusplus
extern "C" {
#endif

PM_EXPORT void vec_add_f32(const float* a, const float* b, float* out, int n);
PM_EXPORT void vec_mul_f32(const float* a, const float* b, float* out, int n);
PM_EXPORT void matmul_f32(const float* a, const float* b, float* out, int m, int k, int n);
PM_EXPORT void bs_call_batch_f32(
    const float* spots,
    const float* strikes,
    const float* rates,
    const float* vols,
    const float* expiries,
    float* out,
    int n
);
PM_EXPORT void bs_put_batch_f32(
    const float* spots,
    const float* strikes,
    const float* rates,
    const float* vols,
    const float* expiries,
    float* out,
    int n
);

#ifdef __cplusplus
}
#endif

#endif /* PANAMA_MATRIX_H */
