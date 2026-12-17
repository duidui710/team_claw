//go:build !captureprofile

package main

import "time"

type captureProfile struct{}
type gateProfile struct{}
type batchProfile struct{}
type packetProfile struct{}

func (*batchProfile) add(packetProfile)         {}
func profileEnqueue(*captureGate) packetProfile { return packetProfile{} }
func (*plugin) profileOnTick()                  {}

func profileTick(tick uint32) uint32                            { return tick }
func profileNow() time.Time                                     { return time.Time{} }
func (*plugin) profileValue(string, int64)                      {}
func (*plugin) profileFlush()                                   {}
func (*stream) profileGate(*captureGate, bool, time.Time, bool) {}
func (*stream) profileResume(*captureGate)                      {}
func (*plugin) profileDispatch(*captureBatch, time.Time)        {}
func (*plugin) profileReceipt(*captureBatch, time.Time)         {}
