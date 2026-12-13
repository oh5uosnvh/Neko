//go:build android

package libcore

import (
	"fmt"
	"github.com/oschwald/maxminddb-golang"
	"github.com/ulikunitz/xz"
	"golang.org/x/mobile/asset"
	"io"
)

func init() {
	openPackagedGeoIP = func() (*maxminddb.Reader, error) {
		f, err := asset.Open(apkAssetPrefixSingBox + geoipDat + ".xz")
		if err != nil {
			return nil, err
		}
		defer f.Close()
		zr, err := xz.NewReader(f)
		if err != nil {
			return nil, err
		}
		const maxSize = 48 << 20
		b, err := io.ReadAll(io.LimitReader(zr, maxSize+1))
		if err != nil {
			return nil, err
		}
		if len(b) > maxSize {
			return nil, fmt.Errorf("packaged GeoIP exceeds %d bytes", maxSize)
		}
		return maxminddb.FromBytes(b)
	}
}
