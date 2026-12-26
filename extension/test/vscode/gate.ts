import { type AddressInfo, connect, createServer, type Socket } from 'node:net';

/** Stands between the engine and the database, and can hold new connections back. */
export class Gate {
  private readonly server = createServer((client) => {
    client.on('error', () => {});
    this.waiting.push(client);
    this.arrived?.();
    if (this.open) {
      this.release();
    }
  });
  private waiting: Socket[] = [];
  private open = true;
  private arrived?: () => void;

  async start(): Promise<number> {
    await new Promise<void>((resolve) => this.server.listen(0, '127.0.0.1', resolve));
    return (this.server.address() as AddressInfo).port;
  }

  /** @returns a promise that is done when the engine is waiting behind the gate */
  hold(): Promise<void> {
    this.open = false;
    return new Promise((resolve) => (this.arrived = resolve));
  }

  release(): void {
    this.open = true;
    for (const client of this.waiting.splice(0)) {
      const database = connect(5433, '127.0.0.1');
      database.on('error', () => client.destroy()).on('close', () => client.destroy());
      client.on('close', () => database.destroy());
      client.pipe(database).pipe(client);
    }
  }

  stop(): void {
    this.release();
    this.server.close();
  }
}
