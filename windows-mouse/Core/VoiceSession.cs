using System.Buffers.Binary;
using System.Globalization;
using System.Text;

namespace WearShifter;

/// <summary>由平台验证前台窗口、控件与选区。只把本段已确认的后缀传给自动纠错。</summary>
public interface ITextTarget
{
    // 不支持读取选区的聊天框只接收整段确认文字，不用退格猜测正在修订的内容。
    bool CommitWhole => false;
    Reply Begin(bool recheck);
    Reply Replace(string suffix, string insertion);
    Reply Key(VoiceOp op, int count);
    void End();
}

public sealed class VoiceSession(ITextTarget target)
{
    private static readonly UTF8Encoding Utf8 = new(false, true);
    private readonly MemoryStream bytes = new();
    private bool opened, waiting, assembling;
    private int deletes;
    private string confirmed = "";

    public void Reset()
    {
        target.End();
        opened = waiting = assembling = false;
        ClearBytes();
        confirmed = "";
    }

    private void ClearBytes()
    {
        bytes.GetBuffer().AsSpan(0, (int)bytes.Length).Clear();
        bytes.SetLength(0);
    }

    public Reply Accept(ReadOnlySpan<byte> data)
    {
        var result = Frame.ValidVoice(data) ? Apply(data) : Reply.Rejected;
        if (result is not (Reply.Ok or Reply.Waiting)) Reset();
        return result;
    }

    private Reply Apply(ReadOnlySpan<byte> data)
    {
        var op = (VoiceOp)data[0];
        if (op is VoiceOp.Start or VoiceOp.CheckFocus)
        {
            if (op == VoiceOp.Start) Reset();
            else if (!waiting) return Reply.Rejected;
            var status = target.Begin(op == VoiceOp.CheckFocus);
            opened = status == Reply.Ok;
            waiting = status == Reply.Waiting;
            return status;
        }
        if (!opened) return Reply.Rejected;
        if (op is VoiceOp.Single or VoiceOp.First or VoiceOp.Middle or VoiceOp.Last)
        {
            var first = op is VoiceOp.First or VoiceOp.Single;
            if (first == assembling || bytes.Length + data.Length - 3 > 4096) return Reply.Rejected;
            if (first) deletes = BinaryPrimitives.ReadUInt16LittleEndian(data[1..]);
            bytes.Write(data[3..]);
            assembling = op is VoiceOp.First or VoiceOp.Middle;
            if (assembling) return Reply.Ok;

            string addition;
            try { addition = Utf8.GetString(bytes.GetBuffer(), 0, (int)bytes.Length); }
            catch (DecoderFallbackException) { return Reply.Rejected; }
            finally { ClearBytes(); }
            if (addition.Any(c => char.IsControl(c) || c is '\u2028' or '\u2029')) return Reply.Rejected;
            // 安卓按字素计算退格。跨分片先拼好 UTF-8，禁止删到上一段或原有文字。
            var starts = StringInfo.ParseCombiningCharacters(confirmed);
            if (deletes > starts.Length) return Reply.Rejected;
            var cut = deletes == 0 ? confirmed.Length : starts[^deletes];
            string next = confirmed[..cut] + addition;
            if (Utf8.GetByteCount(next) > 4096) return Reply.Rejected;
            var result = target.CommitWhole ? Reply.Ok : target.Replace(confirmed[cut..], addition);
            if (result == Reply.Ok) confirmed = next;
            return result;
        }

        if (assembling) return Reply.Rejected;
        if (target.CommitWhole && confirmed.Length != 0)
        {
            // 封段、手动按键、完成、发送共用同一边界。焦点变化时既不输入也不发后续按键。
            var result = target.Replace("", confirmed);
            if (result != Reply.Ok) return result;
        }
        confirmed = "";
        if (op == VoiceOp.Seal) return Reply.Ok;
        if (op == VoiceOp.End) { Reset(); return Reply.Ok; }
        var key = target.Key(op, data.Length == 2 ? data[1] : 1);
        if (op == VoiceOp.Send) Reset();
        return key;
    }
}
