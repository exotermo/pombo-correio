import { CopyButton } from "./CopyButton";
import { Dialog } from "./Dialog";

/** Shows a credential exactly once. There is no way to reopen it: the server only ever returns it in the creation/rotation response. */
export function SecretDialog({ secret, onClose }: { secret: { title: string; lines: { label: string; value: string }[] } | null; onClose: () => void }) {
  return <Dialog open={secret !== null} title={secret?.title ?? ""} onClose={onClose}>
    {secret && <>
      <p className="error"><strong>Copie agora.</strong> Este segredo não será exibido novamente; se perdê-lo, será preciso rotacioná-lo.</p>
      {secret.lines.map((line) => <div className="secret-line" key={line.label}>
        <span className="muted">{line.label}</span><code className="secret-box">{line.value}</code><CopyButton text={line.value} />
      </div>)}
      <div className="dialog-actions"><button className="primary" onClick={onClose}>Já guardei em local seguro</button></div>
    </>}
  </Dialog>;
}
