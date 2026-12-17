//go:build capturebench

// This artifact intentionally drops capture data. Never publish it.
package main

import "os"

func captureBenchStage() string { return os.Getenv("PLATFORM_BENCH_STAGE") }
