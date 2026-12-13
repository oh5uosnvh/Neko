/*
Copyright (C) 2025 by dyhkwong

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program. If not, see <http://www.gnu.org/licenses/>.
*/

package juicity

import (
	"context"
	"fmt"
	"time"

	"github.com/sagernet/quic-go"
	"github.com/sagernet/quic-go/congestion"
	congestion_meta1 "github.com/sagernet/sing-quic/congestion_meta1"
	congestion_meta2 "github.com/sagernet/sing-quic/congestion_meta2"
	"github.com/sagernet/sing/common/ntp"
)

// Resolve the option at construction, but allocate a sender per QUIC connection.
type congestionFactory func(timeFunc func() time.Time, size congestion.ByteCount) congestion.CongestionControl

func selectCongestion(name string) (congestionFactory, error) {
	switch name {
	case "cubic", "new_reno":
		return func(now func() time.Time, size congestion.ByteCount) congestion.CongestionControl {
			return congestion_meta1.NewCubicSender(congestion_meta1.DefaultClock{TimeFunc: now}, size, name == "new_reno", nil)
		}, nil
	case "", "bbr":
		return func(now func() time.Time, size congestion.ByteCount) congestion.CongestionControl {
			return congestion_meta2.NewBbrSender(congestion_meta2.DefaultClock{TimeFunc: now}, size, congestion_meta1.InitialCongestionWindow)
		}, nil
	default:
		return nil, fmt.Errorf("unsupported Juicity congestion_control: %q", name)
	}
}

func (f congestionFactory) install(ctx context.Context, conn quic.Connection) {
	now := ntp.TimeFuncFromContext(ctx)
	if now == nil {
		now = time.Now
	}
	conn.SetCongestionControl(f(now, congestion.ByteCount(conn.Config().InitialPacketSize)))
}
