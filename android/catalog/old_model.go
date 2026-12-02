// Run in the android-2504 sing-box checkout with engine-smart-routing.patch applied.
package main

import (
	"bufio"
	"fmt"
	"os"

	"github.com/sagernet/sing-box/common/hydradomain"
)

func main() {
	scanner := bufio.NewScanner(os.Stdin)
	for scanner.Scan() {
		host := scanner.Text()
		fmt.Printf("%s\t%t\n", host, hydradomain.RussianService(host))
	}
	if err := scanner.Err(); err != nil {
		panic(err)
	}
}
