#include <math.h>
#include <stdio.h>

#define PI 3.14159265358979323846
#define SAMPLES 16

int main(void) {
    double freq_hz = 100.0;
    double fs_hz = 800.0; /* Nyquist rate for 100 Hz is 200 Hz */
    double x[SAMPLES];
    double energy = 0.0;
    double sum = 0.0;

    if (fs_hz <= 2.0 * freq_hz) {
        fprintf(stderr, "Warning: Sampling rate %.1f Hz violates Nyquist criterion.\n", fs_hz);
    }

    printf("n\tt (ms)\tx[n] = sin(2*pi*f*n/fs)\n");
    for (int n = 0; n < SAMPLES; n++) {
        double t = (double)n / fs_hz;
        x[n] = sin(2.0 * PI * freq_hz * t);
        energy += x[n] * x[n];
        sum += x[n];
        printf("%2d\t%.3f\t% .6f\n", n, t * 1000.0, x[n]);
    }

    printf("Total signal energy E = %.6f\n", energy);
    printf("Signal mean = %.6f\n", sum / SAMPLES);
    return 0;
}
