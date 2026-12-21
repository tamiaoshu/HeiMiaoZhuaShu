using WearShifter;

sealed class Sink : IDesktop, ITextTarget
{
    public string Text = "";
    public bool CommitWhole { get; init; }
    public bool FocusLost { get; set; }
    public int Writes;
    public int Enters, Count, Presses;
    public bool Down;
    private bool selected;
    public void Move(int x,int y) {}
    public void Scroll(int vertical,int horizontal) {}
    public void Center() {}
    public void Action(int action) {}
    public void Button(int button,bool pressed) { Down=pressed; if(pressed) Presses++; }
    public Reply Begin(bool recheck) => Reply.Ok;
    public Reply Replace(string suffix,string insertion)
    {
        if(FocusLost || !Text.EndsWith(suffix,StringComparison.Ordinal)) return Reply.Moved;
        Writes++;
        Text=Text[..^suffix.Length]+insertion;
        return Reply.Ok;
    }
    public Reply Key(VoiceOp op,int count)
    {
        Count=count;
        if(op==VoiceOp.Send) Enters++;
        if(op==VoiceOp.SelectAll) selected=true;
        if(op==VoiceOp.Backspace && selected) { Text=""; selected=false; }
        return Reply.Ok;
    }
    public void End() {}
}
