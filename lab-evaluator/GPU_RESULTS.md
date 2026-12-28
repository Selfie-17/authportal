# Phase 2 synthetic GPU measurements

RTX A4000, PaddleOCR 3.8, PaddleOCR-VL-1.8. The long edge was 1,800 pixels on both runs. The tests forced fresh recognition and validated both resulting transcriptions against the supplied schema. Each PDF started a new Python process. The first page includes startup.

## Diagnosis

Baseline PID 1611805 retained 8,094 MiB after model load. Paddle reported 7,140 MiB reserved and 2,767 MiB allocated. With auto_growth, PID 1617529 still reserved 7,140 MiB before cache release. Releasing that cache reduced process memory from 8,092 to 3,542 MiB. Native local recognition already caps batches at one. Explicit page, layout and recognition batch sizes of one were confirmed in the merged PaddleX configuration.

An intermittent stall in the bfloat16 embedding kernel also occurred with free GPU memory. Both final runs completed with synchronous CUDA launches. The underlying reason for the stall remains unconfirmed. The previous high-memory run did not have per-process measurements, so its exact breakdown cannot be reconstructed.

NVML device usage includes other device users and reserved memory. The process column isolates this Python PID. Peaks are sampled at 50 ms intervals. Post-page usage is measured after unused cache release. The test measures memory stability on short synthetic pages, not accuracy on real handwriting.

## 2 pages, PID 1627703

Immediately after loading, the process held 8,090 MiB. After releasing unused cache it held 3,528 MiB. Overall device peak including startup was 10,017 MiB.

| Page | Seconds | Device peak during recognition (MiB) | Process peak during recognition (MiB) | Process after release (MiB) |
|---|---:|---:|---:|---:|
| 1 | 11.883 | 8,772 | 6,846 | 3,562 |
| 2 | 3.528 | 8,773 | 6,846 | 3,562 |

## 10 pages, PID 1631738

Immediately after loading, the process held 8,090 MiB. After releasing unused cache it held 3,528 MiB. Overall device peak including startup was 10,108 MiB.

| Page | Seconds | Device peak during recognition (MiB) | Process peak during recognition (MiB) | Process after release (MiB) |
|---|---:|---:|---:|---:|
| 1 | 12.842 | 8,849 | 6,846 | 3,562 |
| 2 | 3.624 | 8,838 | 6,846 | 3,562 |
| 3 | 3.995 | 8,838 | 6,846 | 3,562 |
| 4 | 3.744 | 8,838 | 6,846 | 3,562 |
| 5 | 4.026 | 8,839 | 6,846 | 3,562 |
| 6 | 3.730 | 8,881 | 6,846 | 3,562 |
| 7 | 3.950 | 8,880 | 6,846 | 3,562 |
| 8 | 3.634 | 8,835 | 6,846 | 3,562 |
| 9 | 4.024 | 8,817 | 6,846 | 3,562 |
| 10 | 3.725 | 8,818 | 6,846 | 3,562 |
