package conntrack

import (
	"io"
	"sync"

	"github.com/sagernet/sing/common/x/list"
)

var (
	connAccess     sync.RWMutex
	openConnection list.List[io.Closer]
)

func Count() int {
	if !Enabled {
		return 0
	}
	connAccess.RLock()
	defer connAccess.RUnlock()
	return openConnection.Len()
}

func List() []io.Closer {
	if !Enabled {
		return nil
	}
	connAccess.RLock()
	defer connAccess.RUnlock()
	connList := make([]io.Closer, 0, openConnection.Len())
	for element := openConnection.Front(); element != nil; element = element.Next() {
		connList = append(connList, element.Value)
	}
	return connList
}

func Close() {
	if !Enabled {
		return
	}
	connAccess.Lock()
	// Transfer ownership under the lock. Close may synchronously call back into
	// tracking; connections admitted while the snapshot drains belong to the new path.
	pending := make([]io.Closer, 0, openConnection.Len())
	for element := openConnection.Front(); element != nil; element = openConnection.Front() {
		pending = append(pending, openConnection.Remove(element))
		element.Value = nil
	}
	connAccess.Unlock()
	for _, c := range pending {
		_ = c.Close()
	}
}

func closeTracked(element *list.Element[io.Closer]) error {
	connAccess.Lock()
	c := element.Value
	if c != nil {
		openConnection.Remove(element)
		element.Value = nil
	}
	connAccess.Unlock()
	if c == nil {
		return nil
	}
	return c.Close()
}
