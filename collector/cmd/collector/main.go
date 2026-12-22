package main

import (
	"context"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"os"
	"os/signal"
	"path/filepath"
	"time"

	"github.com/Cookie-Boy/LANSolver/collector/internal/config"
	"github.com/Cookie-Boy/LANSolver/collector/internal/delivery"
	"github.com/Cookie-Boy/LANSolver/collector/internal/identity"
	"github.com/Cookie-Boy/LANSolver/collector/internal/metrics"
	"github.com/Cookie-Boy/LANSolver/collector/internal/runner"
	"github.com/shirou/gopsutil/v4/host"
)

func run(args []string, out io.Writer) error {
	flags := flag.NewFlagSet("collector", flag.ContinueOnError)
	flags.SetOutput(out)
	server := flags.String("server", "", "адрес сервера, например http://192.168.1.10:8080")
	interval := flags.Duration("interval", 10*time.Second, "интервал отправки (от 5s до 5m)")
	stateFile := flags.String("state-file", "", "файл UUID; по умолчанию <UserConfigDir>/LANSolver/node-id")
	checkHost := flags.Bool("check-host", false, "проверить чтение сведений об ОС через gopsutil и завершиться")
	version := flags.Bool("version", false, "показать версию")
	flags.Usage = func() {
		fmt.Fprintln(out, "LANSolver collector 0.2.0 — сборщик метрик.\nИспользование: collector --server http://<сервер>:8080 [параметры]")
		flags.PrintDefaults()
	}
	if err := flags.Parse(args); err != nil {
		if errors.Is(err, flag.ErrHelp) {
			return nil
		}
		return err
	}
	if flags.NArg() != 0 {
		return fmt.Errorf("неожиданные аргументы: %v", flags.Args())
	}
	if *version {
		_, err := fmt.Fprintln(out, "LANSolver collector 0.2.0")
		return err
	}
	if *checkHost {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		platform, family, version, err := host.PlatformInformationWithContext(ctx)
		if err != nil {
			return fmt.Errorf("сведения об ОС: %w", err)
		}
		_, err = fmt.Fprintf(out, "gopsutil: platform=%s family=%s version=%s\n", platform, family, version)
		return err
	}
	if err := config.Validate(*server, *interval); err != nil {
		return err
	}
	if *stateFile == "" {
		dir, err := os.UserConfigDir()
		if err != nil {
			return fmt.Errorf("задайте --state-file: %w", err)
		}
		*stateFile = filepath.Join(dir, "LANSolver", "node-id")
	}
	id, err := identity.Load(*stateFile)
	if err != nil {
		return fmt.Errorf("файл идентичности: %w", err)
	}
	logger := log.New(out, "collector: ", log.LstdFlags)
	logger.Printf("nodeId=%s server=%s interval=%s state-file=%s", id, *server, *interval, *stateFile)
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()
	r := runner.Runner{
		Interval: *interval,
		Info:     metrics.NodeInfo,
		NewSource: func(ctx context.Context) runner.Source {
			return metrics.NewSampler(ctx)
		},
		Sender: delivery.New(*server, id, logger.Printf),
		Log:    logger.Printf,
	}
	err = r.Run(ctx)
	if errors.Is(err, context.Canceled) {
		logger.Print("остановлен")
		return nil
	}
	return err
}

func main() {
	if err := run(os.Args[1:], os.Stdout); err != nil {
		fmt.Fprintln(os.Stderr, "collector:", err)
		os.Exit(1)
	}
}
