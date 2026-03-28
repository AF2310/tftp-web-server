package assignment3;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Locale;

public class TFTPServer
{
	// default port, can be overridden by command line arg
	public static int TFTPPORT = 4970;
	// max udp packet size for tftp is 4 bytes header + 512 bytes data
	public static final int BUFSIZE = 516;
	// default read dir, where server looks for files to send
	public static String READDIR = "public/read/";
	// default write dir, where server stores uploaded files
	public static String WRITEDIR = "public/write/";

	// wait 5 seconds for ack or data before retrying - readme says 5 sec
	public static final int SOCKET_TIMEOUT_MS = 5000;
	// give up after 3 retries - readme says retry limit 3
	public static final int MAX_RETRIES = 3;

	// OP codes from rfc 1350
	public static final int OP_RRQ = 1;
	public static final int OP_WRQ = 2;
	public static final int OP_DAT = 3;
	public static final int OP_ACK = 4;
	public static final int OP_ERR = 5;

	// error codes from rfc 1350
	public static final int ERR_UNDEFINED   = 0;
	public static final int ERR_NOT_FOUND   = 1;
	public static final int ERR_ACCESS      = 2;
	public static final int ERR_DISK_FULL   = 3;
	public static final int ERR_ILLEGAL_OP  = 4;
	public static final int ERR_UNKNOWN_TID = 5;
	public static final int ERR_FILE_EXISTS = 6;

	public static final long MIN_FILE_SIZE_BYTES = 1;
	public static final long MAX_FILE_SIZE_BYTES = 10L * 1024L * 1024L;
	public static final String[] ALLOWED_EXTENSIONS = {
			".txt", ".pdf", ".doc", ".docx", ".jpg", ".png"
	};

	public static void main(String[] args)
	{
		// accept optional port read_dir write_dir args
		if (args.length == 3)
		{
			TFTPPORT = Integer.parseInt(args[0]);
			READDIR  = args[1];
			WRITEDIR = args[2];
		}
		else if (args.length > 0)
		{
			System.err.printf("usage: java %s [port] [read_dir] [write_dir]\n",
					TFTPServer.class.getCanonicalName());
			System.exit(1);
		}

		try
		{
			TFTPServer server = new TFTPServer();
			server.start();
		}
		catch (SocketException e)
		{
			e.printStackTrace();
		}
	}

	private void start() throws SocketException
	{
		byte[] buf = new byte[BUFSIZE];

		// bind to the listening port
		DatagramSocket socket = new DatagramSocket(null);
		SocketAddress localBindPoint = new InetSocketAddress(TFTPPORT);
		socket.bind(localBindPoint);

		System.out.printf("Listening at port %d for new requests\n", TFTPPORT);

		while (true)
		{
			// block until a new request arrives
			final InetSocketAddress clientAddress = receiveFrom(socket, buf);

			if (clientAddress == null)
				continue;

			final StringBuffer requestedFile = new StringBuffer();
			final int reqtype = ParseRQ(buf, requestedFile);

			// handle each client on its own thread so server stays available
			new Thread()
			{
				@Override
				public void run()
				{
					try
					{
						DatagramSocket sendSocket = new DatagramSocket(0);
						sendSocket.connect(clientAddress);

						// log which kind of request came in
						System.out.printf("%s request from %s using port %d\n",
								(reqtype == OP_RRQ) ? "Read" : "Write",
								clientAddress.getHostName(),
								clientAddress.getPort());

						if (reqtype == OP_RRQ)
						{
							// prepend read dir to the file name before handling
							requestedFile.insert(0, READDIR);
							HandleRQ(sendSocket, requestedFile.toString(), OP_RRQ);
						}
						else
						{
							// prepend write dir to the file name before handling
							requestedFile.insert(0, WRITEDIR);
							HandleRQ(sendSocket, requestedFile.toString(), OP_WRQ);
						}

						sendSocket.close();
					}
					catch (SocketException e)
					{
						e.printStackTrace();
					}
				}
			}.start();
		}
	}

	/**
	 * Reads the first block of data, i.e., the request for an action (read or write).
	 * @param socket (socket to read from)
	 * @param buf (where to store the read data)
	 * @return socketAddress (the socket address of the client)
	 */
	private InetSocketAddress receiveFrom(DatagramSocket socket, byte[] buf)
	{
		// create datagram packet
		DatagramPacket packet = new DatagramPacket(buf, buf.length);

		// receive packet from client
		try
		{
			socket.receive(packet);
		}
		catch (IOException e)
		{
			e.printStackTrace();
			return null;
		}

		// get client address and port from the packet
		return new InetSocketAddress(packet.getAddress(), packet.getPort());
	}

	/**
	 * Parses the request in buf to retrieve the type of request and requestedFile
	 *
	 * @param buf (received request)
	 * @param requestedFile (name of file to read/write)
	 * @return opcode (request type: RRQ or WRQ)
	 */
	private int ParseRQ(byte[] buf, StringBuffer requestedFile)
	{
		// first two bytes are the opcode big endian
		int opcode = ((buf[0] & 0xff) << 8) | (buf[1] & 0xff);

		// filename follows the opcode and ends at the first null byte
		int i = 2;
		StringBuilder nameBuilder = new StringBuilder();
		while (i < buf.length && buf[i] != 0)
		{
			nameBuilder.append((char) (buf[i] & 0xff));
			i++;
		}

		requestedFile.append(nameBuilder.toString());

		return opcode;
	}

	/**
	 * Handles RRQ and WRQ requests
	 *
	 * @param sendSocket (socket used to send/receive packets)
	 * @param requestedFile (name of file to read/write)
	 * @param opcode (RRQ or WRQ)
	 */
	private void HandleRQ(DatagramSocket sendSocket, String requestedFile, int opcode)
	{
		if (opcode == OP_RRQ)
		{
			// send file to client block by block
			send_DATA_receive_ACK(sendSocket, requestedFile);
		}
		else if (opcode == OP_WRQ)
		{
			// receive file from client block by block
			receive_DATA_send_ACK(sendSocket, requestedFile);
		}
		else
		{
			System.err.println("Invalid request. Sending an error packet.");
			send_ERR(sendSocket, ERR_ILLEGAL_OP, "Illegal TFTP operation");
		}
	}

	/**
	 * Sends a file to the client .
	 * Reads the file in 512-byte blocks and sends each as a packet.
	 * Retransmits block if no valid ACK arrives in time.
	 * Does NOT advance on wrong block retransmits instead .
	 * Sends ERROR and stops after max entries reached.
	 */
	private boolean send_DATA_receive_ACK(DatagramSocket sendSocket, String requestedFile)
	{
		File file = new File(requestedFile);
		if (!file.exists() || !file.isFile())
		{
			send_ERR(sendSocket, ERR_NOT_FOUND, "File not found");
			return false;
		}

		try (FileInputStream input = new FileInputStream(file))
		{
			// set how long we wait for each ack before retrying
			sendSocket.setSoTimeout(SOCKET_TIMEOUT_MS);

			int blockNumber = 1;
			byte[] readBuffer = new byte[512];
			boolean finished = false;

			while (!finished)
			{
				// read up to 512 bytes from the file
				int dataLen = input.read(readBuffer);
				if (dataLen == -1)
				{
					// file ended exactly on block boundary send empty last block
					dataLen = 0;
					finished = true;
				}
				else if (dataLen < 512)
				{
					// less than full block means this is the last one
					finished = true;
				}

				// build DATA packet: 2 byte opcode + 2 byte block + data payload
				byte[] dataPacket = new byte[4 + dataLen];
				dataPacket[0] = 0;
				dataPacket[1] = (byte) OP_DAT;
				dataPacket[2] = (byte) ((blockNumber >> 8) & 0xff);
				dataPacket[3] = (byte) (blockNumber & 0xff);
				if (dataLen > 0)
				{
					System.arraycopy(readBuffer, 0, dataPacket, 4, dataLen);
				}

				int tries = 0;
				boolean ackOk = false;

				// keep sending until we get the right ack or exhaust retries
				while (tries <= MAX_RETRIES && !ackOk)
				{
					sendSocket.send(new DatagramPacket(dataPacket, dataPacket.length));
					System.out.println("DATA block " + blockNumber + " sent (try " + (tries + 1) + ")");

					try
					{
						byte[] inBuf = new byte[BUFSIZE];
						DatagramPacket in = new DatagramPacket(inBuf, inBuf.length);
						sendSocket.receive(in);

						int op       = ((inBuf[0] & 0xff) << 8) | (inBuf[1] & 0xff);
						int ackBlock = ((inBuf[2] & 0xff) << 8) | (inBuf[3] & 0xff);

						if (op == OP_ERR)
						{
							System.out.println("Client sent ERROR packet. Closing connection.");
							return false;
						}

						if (op == OP_ACK && ackBlock == blockNumber)
						{
							// correct ack received move to next block
							ackOk = true;
						}
						else
						{
							// wrong block number (problem 3) or unexpected opcode
							// do not advance just count as a retry and resend
							System.out.println("Wrong ACK block=" + ackBlock
									+ " expected=" + blockNumber + " retransmitting");
							tries++;
						}
					}
					catch (SocketTimeoutException timeout)
					{
						// no ack received in time (problem 1) count retry and resend
						System.out.println("Timeout block " + blockNumber + " retry " + tries);
						tries++;
					}
				}

				if (!ackOk)
				{
					// out of retries tell client and abort
					System.out.println("Max retries for block " + blockNumber + " sending error");
					send_ERR(sendSocket, ERR_UNDEFINED, "Transfer timeout");
					return false;
				}

				// block numbers wrap at 65535 per rfc 1350
				blockNumber = (blockNumber + 1) & 0xffff;
			}

			return true;
		}
		catch (IOException e)
		{
			e.printStackTrace();
			send_ERR(sendSocket, ERR_ACCESS, "Access violation");
			return false;
		}
	}

	/**
	 * Receives a file from the client .
	 * Sends ack  first then waits for DATA blocks.
	 * Retransmits last ack if no data block arrives in time.
	 * Sends error and stops after max retries reached.
	 */
	private boolean receive_DATA_send_ACK(DatagramSocket sendSocket, String requestedFile)
	{
		if (!isAllowedExtension(requestedFile))
		{
			send_ERR(sendSocket, ERR_UNDEFINED, "Invalid file type");
			return false;
		}

		File file = new File(requestedFile);
		if (file.exists())
		{
			// reject to avoid overwriting an existing file
			send_ERR(sendSocket, ERR_FILE_EXISTS, "File already exists");
			return false;
		}

		// ensure parent directories exist
		File parent = file.getParentFile();
		if (parent != null && !parent.exists())
		{
			parent.mkdirs();
		}

		try (FileOutputStream output = new FileOutputStream(file))
		{
			// timeout lets us detect when client sends nothing 
			sendSocket.setSoTimeout(SOCKET_TIMEOUT_MS);

			int expectedBlock = 1;
			int retries = 0;
			long totalBytesWritten = 0;

			while (retries <= MAX_RETRIES)
			{
				// send ack for previous block (block 0 on first iteration)
				// this prompts the client to send the next data block
				send_ACK(sendSocket, expectedBlock - 1);
				System.out.println("ACK " + (expectedBlock - 1) + " sent (retry " + retries + ")");

				try
				{
					byte[] inBuf = new byte[BUFSIZE];
					DatagramPacket in = new DatagramPacket(inBuf, inBuf.length);
					sendSocket.receive(in);

					int op    = ((inBuf[0] & 0xff) << 8) | (inBuf[1] & 0xff);
					int block = ((inBuf[2] & 0xff) << 8) | (inBuf[3] & 0xff);

					if (op == OP_ERR)
					{
						System.out.println("Client sent ERROR packet. Closing connection.");
						return false;
					}

					if (op != OP_DAT)
					{
						// something other than data came in ignore and retry
						retries++;
						continue;
					}

					if (block != expectedBlock)
					{
						// wrong block number ignore and retry
						System.out.println("Wrong DATA block " + block + " expected " + expectedBlock);
						retries++;
						continue;
					}

					// write the payload bytes to file skipping the 4-byte header
					int payloadLen = in.getLength() - 4;
					if (payloadLen < 0) payloadLen = 0;

					if (totalBytesWritten + payloadLen > MAX_FILE_SIZE_BYTES)
					{
						send_ERR(sendSocket, ERR_UNDEFINED, "File exceeds size limit");
						return false;
					}

					if (payloadLen > 0)
					{
						output.write(inBuf, 4, payloadLen);
						totalBytesWritten += payloadLen;
					}

					// ack the block we just received
					send_ACK(sendSocket, expectedBlock);

					// reset retry counter on a good block
					retries = 0;
					expectedBlock = (expectedBlock + 1) & 0xffff;

					if (payloadLen < 512)
					{
						if (totalBytesWritten < MIN_FILE_SIZE_BYTES)
						{
							send_ERR(sendSocket, ERR_UNDEFINED, "File size below minimum");
							return false;
						}
						// last block signal - transfer complete
						return true;
					}
				}
				catch (SocketTimeoutException timeout)
				{
					// client not sending data  increment retry and loop to resend ack
					System.out.println("Timeout waiting for DATA block " + expectedBlock
							+ " retry " + retries);
					retries++;
				}
			}

			// too many retries give up
			System.out.println("Max retries waiting for DATA block " + expectedBlock);
			send_ERR(sendSocket, ERR_UNDEFINED, "Transfer timeout");
			return false;
		}
		catch (IOException e)
		{
			e.printStackTrace();
			send_ERR(sendSocket, ERR_ACCESS, "Access violation");
			return false;
		}
		finally
		{
			if (file.exists() && file.length() < MIN_FILE_SIZE_BYTES)
			{
				file.delete();
			}
			if (file.exists() && file.length() > MAX_FILE_SIZE_BYTES)
			{
				file.delete();
			}
		}
	}

	private boolean isAllowedExtension(String requestedFile)
	{
		String lowerName = requestedFile.toLowerCase(Locale.ROOT);
		for (String extension : ALLOWED_EXTENSIONS)
		{
			if (lowerName.endsWith(extension))
			{
				return true;
			}
		}
		return false;
	}

	// send a 4-byte ACK packet
	private void send_ACK(DatagramSocket sendSocket, int blockNumber)
	{
		try
		{
			byte[] ack = new byte[4];
			ack[0] = 0;
			ack[1] = (byte) OP_ACK;
			ack[2] = (byte) ((blockNumber >> 8) & 0xff);
			ack[3] = (byte) (blockNumber & 0xff);
			sendSocket.send(new DatagramPacket(ack, ack.length));
		}
		catch (IOException e)
		{
			e.printStackTrace();
		}
	}

	// send a tftp ERROR packet
	private void send_ERR(DatagramSocket sendSocket, int errorCode, String errorMessage)
	{
		try
		{
			byte[] msg = errorMessage.getBytes();
			byte[] err = new byte[4 + msg.length + 1];
			err[0] = 0;
			err[1] = (byte) OP_ERR;
			err[2] = (byte) ((errorCode >> 8) & 0xff);
			err[3] = (byte) (errorCode & 0xff);
			System.arraycopy(msg, 0, err, 4, msg.length);
			err[err.length - 1] = 0; // null terminate message per rfc 1350
			sendSocket.send(new DatagramPacket(err, err.length));
		}
		catch (IOException e)
		{
			e.printStackTrace();
		}
	}
}



