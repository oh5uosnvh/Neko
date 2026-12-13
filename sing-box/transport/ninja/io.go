package ninja

import "io"

func writeFull(w io.Writer, p []byte) (int, error) {
	total := 0
	for len(p) != 0 {
		n, err := w.Write(p)
		total += n
		if err != nil {
			return total, err
		}
		if n == 0 {
			return total, io.ErrShortWrite
		}
		p = p[n:]
	}
	return total, nil
}
