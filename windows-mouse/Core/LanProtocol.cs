using System.Buffers.Binary;
using System.Globalization;
using System.Net.Security;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;

namespace WearShifter;

public static class LanProtocol
{
    public const int Port = 54365;
    public static readonly TimeSpan PairingWindow = TimeSpan.FromSeconds(90);
    public static readonly TimeSpan ConfirmationTime = TimeSpan.FromSeconds(45);
    public static readonly TimeSpan ConnectTime = TimeSpan.FromSeconds(6);

    public static X509Certificate2 NewCertificate()
    {
        using var rsa = RSA.Create(2048);
        var request = new CertificateRequest("CN=WearShifter",rsa,HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false,false,0,true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature | X509KeyUsageFlags.KeyEncipherment,true));
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(new OidCollection { new("1.3.6.1.5.5.7.3.1") },true));
        return request.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1),DateTimeOffset.UtcNow.AddYears(10));
    }

    // 发现消息仅用于定位地址。配对和重连必须通过下面的 TLS 握手。
    public static byte[]? DiscoveryReply(byte[] request, string host, byte[] fingerprint)
    {
        if (request.Length != 24 || !request.AsSpan(0,8).SequenceEqual("LX-FIND1"u8)) return null;
        var name = Encoding.UTF8.GetBytes(host);
        if (name.Length is < 1 or > 96 || fingerprint.Length != 32) return null;
        return [.. "LX-HOST1"u8, .. request[8..], .. fingerprint, .. name];
    }

    public static async Task<string> Authenticate(SslStream tls, X509Certificate2 certificate,
        string? trustedKey, Func<string,CancellationToken,Task<bool>>? confirm, CancellationToken stopped)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stopped);
        timeout.CancelAfter(ConnectTime);
        var token = timeout.Token;
        await tls.AuthenticateAsServerAsync(new SslServerAuthenticationOptions
        {
            ServerCertificate=certificate,
            EnabledSslProtocols=SslProtocols.Tls12 | SslProtocols.Tls13,
            AllowRenegotiation=false,
            AllowTlsResume=false
        },token);

        // 固定 P-256 公钥编码，先承诺随机数，之后才发送不可预测的挑战。
        var hello = new byte[5+91+32];
        await tls.ReadExactlyAsync(hello,token);
        if (!hello.AsSpan(0,4).SequenceEqual("LXW1"u8) || hello[4] is not (1 or 2))
            throw new InvalidDataException("不支持的连接版本");
        bool pairing = hello[4] == 1;
        var key = hello[5..96];
        var keyId = Convert.ToBase64String(key);
        if (pairing ? confirm == null : trustedKey != keyId)
        {
            await tls.WriteAsync(new byte[] { 0 },token);
            throw new AuthenticationException("手机未授权");
        }

        using var verifier = ECDsa.Create();
        verifier.ImportSubjectPublicKeyInfo(key,out var used);
        if (used != key.Length || verifier.ExportParameters(false).Curve.Oid.Value != "1.2.840.10045.3.1.7")
            throw new AuthenticationException("手机密钥格式无效");
        byte[] challenge = RandomNumberGenerator.GetBytes(32);
        byte[] request = [1, .. challenge];
        await tls.WriteAsync(request,token);
        var reveal = new byte[33];
        await tls.ReadExactlyAsync(reveal,token);
        if (reveal[32] is < 8 or > 72) throw new InvalidDataException("签名长度无效");
        var signature = new byte[reveal[32]];
        await tls.ReadExactlyAsync(signature,token);
        var identity = certificate.GetCertHash(HashAlgorithmName.SHA256);
        byte[] context = [.. "WearShifter-LAN-v1"u8, hello[4], .. identity, .. key, .. reveal[..32]];
        if (!CryptographicOperations.FixedTimeEquals(SHA256.HashData(context),hello.AsSpan(96)))
            throw new AuthenticationException("配对校验失败");
        byte[] session = [.. context, .. challenge];
        if (!verifier.VerifyData(session,signature,HashAlgorithmName.SHA256,DSASignatureFormat.Rfc3279DerSequence))
            throw new AuthenticationException("签名无效");

        if (pairing)
        {
            timeout.CancelAfter(ConfirmationTime);
            uint value = BinaryPrimitives.ReadUInt32BigEndian(SHA256.HashData(session)) % 1000000;
            string code = value.ToString("D6",CultureInfo.InvariantCulture);
            await tls.WriteAsync(new byte[]{2},token);
            var answer = new byte[1];
            var approved = confirm!(code,token);
            var remote = tls.ReadExactlyAsync(answer,token).AsTask();
            try
            {
                var first = await Task.WhenAny(approved,remote);
                if (first == approved && !await approved || first == remote && (remote.IsFaulted || remote.IsCanceled))
                    throw new AuthenticationException("配对已取消");
                await remote;
                if (answer[0]!=3 || !await approved || token.IsCancellationRequested)
                    throw new AuthenticationException("未确认配对");
            }
            finally
            {
                if (!remote.IsCompleted || !approved.IsCompleted) await timeout.CancelAsync();
            }
        }
        await tls.WriteAsync(new byte[]{3},token);
        return keyId;
    }
}
