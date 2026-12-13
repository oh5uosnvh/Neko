package libcore

import (
	"context"
	"errors"
	"io"
	"net"
	"syscall"
)

// Nonnegative results are RTT milliseconds. Classify before gomobile flattens the
// error chain (and without passing the request URL or dial destination to Android).
const (
	ControlProbeUnavailable int32 = -1
	ControlProbeTimeout     int32 = -2
	ControlProbeReset       int32 = -3
	ControlProbeRefused     int32 = -4
	ControlProbeDNS         int32 = -5
	ControlProbeClosed      int32 = -6
	ControlProbeCanceled    int32 = -7
)

func controlProbeResult(ms int32, err error) int32 {
	var dnsErr *net.DNSError
	var netErr net.Error
	switch {
	case err == nil:
		return ms
	case errors.Is(err, context.Canceled):
		return ControlProbeCanceled
	case errors.Is(err, syscall.ECONNRESET):
		return ControlProbeReset
	case errors.Is(err, syscall.ECONNREFUSED):
		return ControlProbeRefused
	case errors.Is(err, context.DeadlineExceeded), errors.Is(err, syscall.ETIMEDOUT),
		errors.As(err, &dnsErr) && dnsErr.Timeout(), errors.As(err, &netErr) && netErr.Timeout():
		return ControlProbeTimeout
	case errors.As(err, &dnsErr):
		return ControlProbeDNS
	case errors.Is(err, io.EOF), errors.Is(err, io.ErrUnexpectedEOF), errors.Is(err, io.ErrClosedPipe), errors.Is(err, syscall.EPIPE):
		return ControlProbeClosed
	default:
		return ControlProbeUnavailable
	}
}

func (b *BoxInstance) MeasureControlLatency(link string, timeout int32, cancellation *LatencyCancellation) int32 {
	if b == nil {
		return ControlProbeUnavailable
	}
	return controlProbeResult(runURLTest(b, link, timeout, cancellation, true))
}
